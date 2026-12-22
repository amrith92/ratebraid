#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../.." && pwd)
srcPath=core/src/main/java/io/ratebraid/core
ref=87deb153ea7ca627953b8d3b2385a31d994243aa
dest=$(mktemp -d "$here/fresh-XXXXXXXX")
echo "Results in $dest/results"
cd "$dest"
mkdir -p src base control results tmp
export W="$dest/tmp" WORK="$dest/tmp"
cp -r "$here"/{bench,stress,twitter} .
cp "$repo/benchmarks/retry-reserve/bench"/{Study,Seed,Trial,Tag,Size}.java bench/
cp "$repo/benchmarks/retry-reserve/bench/java.sh" bench/
for name in IndexedOverflow RatebraidLimiter CollisionReserve PermitLedger;do
  git -C "$repo" show "$ref:$srcPath/$name.java" > "control/$name.java"
  cp "$repo/$srcPath/$name.java" src/
done
git -C "$repo" show "$ref:$srcPath/LifecycleExactTier.java" > base/LifecycleExactTier.java
git -C "$repo" show "$ref:$srcPath/RotatingOverflow.java" | sed 's/ThreadLocalRandom.current().nextLong()/PressureSeed.R.nextLong()/g' > stress/RotatingOverflow.java
if [[ -z ${CP:-} ]]; then
  cat > "$W/study.gradle" <<'GRADLE'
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
  export CP=$(cat "$W/classpath")
fi
export CORE_CP="$CP"
bash "$here/prepare.sh"
case "${1:-small}" in
  small|large|repeat) bash "$here/${1:-small}.sh" ;;
  twitter|capacity)
    ln -s "${ADMISSION_BENCH:?set absolute path of pinned admission-bench checkout}" admission
    sed -i 's@cd ../admission@cd admission@' twitter/*.sh
    if [[ $1 == twitter ]];then bash twitter/run-twitter.sh;else bash twitter/capacity.sh;fi ;;
  *) echo 'choose small, repeat, large, twitter or capacity' >&2;exit 1;;
esac
