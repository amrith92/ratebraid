set -euo pipefail
export W="$PWD/tmp"
here=$PWD
cd ../admission
test "$(git rev-parse HEAD)" = "d79ea3dd0ab136729679fae6cf5a0476b68d01cb"
bash fetch.sh
bash build.sh full
mkdir -p "$W/adapt/bench"
sed 's/withRetryAwareTagIndex(/withOptimizedRetryAwareTagIndex(/' Ratebraid.java > "$W/adapt/bench/Ratebraid.java"
javac -cp "$W/paired:out/classes" -d "$W/adapt" "$W/adapt/bench/Ratebraid.java"
javac -cp out/classes -d out/classes "$here/twitter/Check.java"
data=$here/results
lscpu > "$data/host.txt"
java -version 2>>"$data/host.txt"
sha256sum -c twitter.sha256 > "$data/checks.txt"
ids=(cluster001 cluster002 cluster003 cluster006)
python3 "$here/twitter/check_input.py" "${ids[@]}" > "$data/digests.txt"
java -cp out/classes bench.Check "${ids[@]}" >out/java.txt
diff -u "$data/digests.txt" out/java.txt
java -cp 'out/classes:out/lib/*' bench.Tests exact dense bucket ratebraid
java -cp "$W/adapt:$W/paired:$W/fallback:out/classes:out/lib/*" bench.Tests ratebraid
sed 's@-cp "out/classes@-cp "${OVERLAY}:out/classes@' run.sh > out/study.sh
grep -Fq 'OVERLAY' out/study.sh
export JAVA_TOOL_OPTIONS=""
# Count actual committed spills in separate logical runs. Never time this overlay.
for arm in control optimized;do
  layer="$W/control"
  source=control
  method=withRetryAwareTagIndex
  if [[ $arm == optimized ]];then layer="$W/paired"; source=src; method=withOptimizedRetryAwareTagIndex;fi
  root="$W/instrument-$arm"
  mkdir -p "$root"
  sed -e '/^class PermitLedger {/a\    private static long spills; static { Runtime.getRuntime().addShutdownHook(new Thread(() -> System.err.println("spills=" + spills))); }' -e '/rotating.spill(key, fixedNow, fixedRemainder);/i\                        spills++;' "$here/$source/PermitLedger.java" > "$root/PermitLedger.java"
  javac -cp "$layer:out/classes:out/lib/*" -d "$root" "$root/PermitLedger.java"
  for count in 16384 32768 65536;do
    sed "s/withRetryAwareTagIndex(16384, 8)/$method($count, 8)/" Ratebraid.java > "$root/Ratebraid.java"
    grep -Fq "$method($count, 8)" "$root/Ratebraid.java"
    javac -cp "$layer:out/classes" -d "$root" "$root/Ratebraid.java"
    for s in 17 43 103;do
      file="$data/size-$count-$s-$arm"
      JAVA_TOOL_OPTIONS="-Dsalt=$s" OVERLAY="$root:$W/fallback:$layer" bash out/study.sh logical cluster006 ratebraid > "$file.csv" 2>"$file.log"
      grep '^spills=' "$file.log"
    done
  done
done
