#!/usr/bin/env bash
# Run from this directory. Write to a new working copy of the experiment.
set -euo pipefail
: "${RB_REPO:?set RB_REPO to the absolute path of the pinned checkout}"
test "$(git -C "$RB_REPO" rev-parse HEAD)" = da90fe1fc8e51a3189b1f220dbf8af086ba6390c
git -C "$RB_REPO" diff --quiet HEAD -- core benchmarks/compacting-tags
export WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
mkdir "$WORK/bin" "$WORK/trial"
cp *.java *.py *.sh "$WORK/trial"
cd "$WORK/trial"
mkdir raw
if [[ -z ${CORE_CP:-} ]]; then
    cat > "$WORK/core.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def core = gradle.rootProject.project(':core')
    core.tasks.register('studyClasspath') {
        dependsOn core.tasks.named('testClasses')
        doLast {
            new File(System.getenv('WORK')+'/classpath').text = core.sourceSets.test.runtimeClasspath.asPath
        }
    }
}
GRADLE
    (cd "$RB_REPO"; bash gradlew -I "$WORK/core.gradle" :core:studyClasspath)
    CORE_CP=$(cat "$WORK/classpath")
fi
export CORE_CP
unset OVERLAY
bench="$RB_REPO/benchmarks/compacting-tags"
src="$RB_REPO/core/src/main/java/io/ratebraid/core"
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$CORE_CP" -d "$WORK/bin" "$bench"/{Tag,Study,Size}.java Pressure.java CheckMask.java
python3 - "$WORK" <<'PY'
import pathlib, sys, zipfile
base=pathlib.Path(sys.argv[1])
with zipfile.ZipFile(base/'size.jar','w') as z:
    z.writestr('META-INF/MANIFEST.MF', 'Premain-Class: Size\n\n')
    z.write(base/'bin/Size.class','Size.class')
PY
java -cp "$WORK/bin:$CORE_CP" io.ratebraid.core.CheckMask >raw/masks.log
case "${1:-diagnostics}" in
diagnostics)
    bash replay.sh "$src" "$src"
    bash reserve.sh "$src" "$src"
    bash controls.sh
    bash owner.sh "$src" "$src"
    ;;
pressure)
    bash run.sh Pressure 100000000 500 113100000 131072 962243032 >raw/pressure100.csv 2>raw/pressure100.log
    ;;
*) exit 2 ;;
esac
dest=$(mktemp -d "$OLDPWD/fresh-XXXXXXXX")
cp raw/* "$dest/"
echo "$dest"
