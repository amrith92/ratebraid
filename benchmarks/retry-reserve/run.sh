#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
sourceDir=core/src/main/java/io/ratebraid/core
export W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT
export OUT=$(mktemp -d "$here/fresh-XXXXXXXX")
echo "Results in $OUT"
cd "$W"
mkdir -p bin paired seed ref base src classes
cp -r "$here/bench" .
for file in IndexedOverflow PermitLedger RatebraidLimiter LifecycleExactTier;do
  git -C "$repo" show "da90fe1fc8e51a3189b1f220dbf8af086ba6390c:$sourceDir/$file.java" > "base/$file.java"
done
cp "$repo/$sourceDir"/{CollisionReserve,IndexedOverflow,RatebraidLimiter,PermitLedger}.java src/
mkdir bench/legacy
cp base/{LifecycleExactTier,IndexedOverflow,PermitLedger}.java bench/legacy/
touch bench/legacy/Trace.java
(cd bench && patch -s -p0 <legacy.diff)
if [[ -z ${CP:-} ]]; then
  cat > study.gradle <<'GRADLE'
gradle.projectsEvaluated {
    def module = gradle.rootProject.project(':core')
    module.tasks.register('retryClasspath') {
        dependsOn module.tasks.named('classes')
        doLast {
            new File(System.getenv('W')+'/classpath').text = module.sourceSets.main.runtimeClasspath.asPath
        }
    }
}
GRADLE
  (cd "$repo" && bash gradlew -I "$W/study.gradle" :core:retryClasspath)
  export CP=$(cat classpath)
fi
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$CP" -d classes src/*.java
bash bench/build.sh
bash bench/pair.sh 1000000 17 2 64
if [[ ${1:-smoke} == full ]]; then
  bash bench/sweep.sh
  bash bench/legacy.sh
  bash bench/bursts.sh
  bash bench/explain.sh
  bash bench/pair.sh 100000000 17 2 64
  python3 "$here/audit.py" "$OUT"
fi
