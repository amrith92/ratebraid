#!/usr/bin/env bash
# From the repository root, with JDK 21 and a baseline JMH fat jar.
set -euo pipefail
base=$(realpath "$1")
d=$(realpath -m "$2")
mkdir "$d"
a=benchmarks/segmented-pairs
c=core/src/main/java/io/ratebraid/core
mkdir "$d"/{classes,before,opt,small}
javac -proc:none --release 17 -cp "$base" -d "$d/opt" \
  "$c"/{SharedExactMemory,SegmentedExactTier,LifecycleExactTier,PermitLedger,RatebraidLimiter}.java
# Isolate the smaller directory experiment without editing production files.
sed 's#capacity / (budget == null ? 8 : 4)#capacity / 8#' "$c/SegmentedExactTier.java" >"$d/SegmentedExactTier.java"
! cmp -s "$d/SegmentedExactTier.java" "$c/SegmentedExactTier.java" || exit 1
cp -R "$d/opt/." "$d/small/"
javac -proc:none --release 17 -cp "$d/opt:$base" -d "$d/small" "$d/SegmentedExactTier.java"
javac -proc:none --release 17 -cp "$d/opt:$base" -d "$d/classes" \
  "$a/Trace.java" "$a/Contended.java" benchmarks/convergence/Footprint.java
echo 'Premain-Class: io.ratebraid.core.Footprint' >"$d/meta"
jar cfm "$d/agent.jar" "$d/meta" -C "$d/classes" io/ratebraid/core/Footprint.class
vm=(taskset -c "${CPUS:-1-5}" java -Xms512m -Xmx512m -XX:+UseSerialGC -XX:NewSize=192m)
header=arm,seed,phase,n,allowed,oracle,legalDenied,protected,protectedOracle,p99,p999,g99,g999,d99,over10,over100,maintenance,released,mapped,live,allocated,bytes
trial() {
  local arm=$1 seed=$2 kind=$3 size=48704 v=opt
  local args=()
  case "$arm" in
    before) v=before ;;
    elastic-fit) size=46608 ;;
    elastic-small) v=small; size=47952 ;;
    elastic-narrow) v=small ;;
  esac
  if [[ $kind == graph ]]; then
    args+=("-javaagent:$d/agent.jar")
    for mod in java.lang java.lang.invoke java.lang.ref java.util java.util.concurrent java.util.concurrent.atomic java.util.concurrent.locks java.math java.time java.io java.security; do
      args+=("--add-opens=java.base/$mod=ALL-UNNAMED")
    done
  fi
  "${vm[@]}" "-Xlog:gc,safepoint:file=$d/$arm-$seed-$kind.gc" "${args[@]}" \
    -cp "$d/classes:$d/$v:$base" io.ratebraid.core.Trace "$arm" "$seed" "$kind" "$size"
}
echo "$header" >"$d/graphs.csv"
for arm in before elastic elastic-small elastic-narrow fixed elastic-fit; do
  trial "$arm" 1210 graph >>"$d/graphs.csv"
done
for start in 1200 1210; do
  arms=(before fixed elastic elastic-fit)
  if [[ $start == 1210 ]]; then arms=(before elastic elastic-small elastic-narrow); fi
  echo "$header" >"$d/$start.csv"
  for i in {0..7}; do
    for j in 0 1 3 2; do
      trial "${arms[$(((i+j)%4))]}" "$((start+i))" time >>"$d/$start.csv"
    done
  done
  python3 "$a/summary.py" "$d/$start.csv" >"$d/$start-summary.csv"
done
echo arm,seed,escrow,allowed,p99,p999,g99,g999,d99 >"$d/contended.csv"
for i in {0..7}; do
  for mode in false true; do
    for j in 0 1; do
      if (( (i+j)%2 )); then arm=elastic; v=opt; else arm=before; v=before; fi
      "${vm[@]}" "-Xlog:gc,safepoint:file=$d/$arm-$i-$mode.gc" -cp "$d/classes:$d/$v:$base" \
        io.ratebraid.core.Contended "$arm" "$((1250+i))" "$mode" >>"$d/contended.csv"
    done
  done
done
if [[ -n ${INSTRUCTIVE_DIST:-} ]]; then
  dist=$INSTRUCTIVE_DIST
  for arm in before fixed elastic; do
    cp "$a/CpuWindow.java" "$d/CpuWindow.java"
    v=opt
    if [[ $arm == before ]]; then v=before; fi
    if [[ $arm == elastic ]]; then sed -i 's/withSegmentedExactMemory/withAdaptiveSegmentedExactMemory/' "$d/CpuWindow.java"; fi
    cp="$d/classes:$d/$v:$base:$dist/lib/*"
    javac -proc:none -cp "$cp" -d "$d/classes" "$d/CpuWindow.java"
    java -Xms512m -Xmx512m -XX:+UseSerialGC --enable-native-access=ALL-UNNAMED \
      "-javaagent:$dist/lib/agent.jar" -cp "$cp" io.ratebraid.core.CpuWindow "$d/$arm.rec" 32000 400
    "$dist/bin/instructive" hotspots "$d/$arm.rec" --top 25 >"$d/$arm.hot"
    "$dist/bin/instructive" profile "$d/$arm.rec" 1 --bytes >"$d/$arm.asm"
    python3 benchmarks/analysis/validate_instructive_listing.py "$d/$arm.asm"
  done
fi
