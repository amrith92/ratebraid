#!/usr/bin/env bash
# Run from the repository root on JDK 21. Override CORE_CP for an existing build.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
if [[ -z ${CORE_CP:-} ]]; then
    cat >"$work/study.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def core = gradle.rootProject.project(':core')
    core.tasks.register('tagReplayClasspath') {
        dependsOn core.tasks.named('classes')
        doLast {
            new File(System.getenv('STUDY_CP')).text = core.sourceSets.main.runtimeClasspath.asPath
        }
    }
}
GRADLE
    STUDY_CP="$work/classpath" bash gradlew -I "$work/study.gradle" :core:tagReplayClasspath
    CORE_CP=$(cat "$work/classpath")
fi
out=${RESULTS:-build/tag-replay}
mkdir -p "$out"
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$CORE_CP" -d "$work" "$here"/*.java
python3 - "$work" <<'PY'
import pathlib, sys, zipfile
root = pathlib.Path(sys.argv[1])
with zipfile.ZipFile(root / 'size.jar', 'w') as z:
    z.writestr('META-INF/MANIFEST.MF', 'Premain-Class: Size\n\n')
    z.write(root / 'Size.class', 'Size.class')
PY
opens=()
for pkg in java.lang java.lang.ref java.util java.util.concurrent java.util.concurrent.atomic \
           java.util.concurrent.locks java.time java.lang.invoke java.math java.io java.security; do
    opens+=("--add-opens=java.base/$pkg=ALL-UNNAMED")
done
trial() {
    local name=$1
    shift
    java -XX:ActiveProcessorCount=1 -XX:+UseSerialGC -Xms128m -Xmx2350m \
        -XX:TieredStopAtLevel=4 -javaagent:"$work/size.jar" "${opens[@]}" \
        -cp "$work:$CORE_CP" "$@" >"$out/$name.csv" 2>"$out/$name.log" || {
            cat "$out/$name.log" >&2
            return 1
        }
    cat "$out/$name.csv"
}
if (( $# == 0 )); then set -- 1000000 10000000 100000000; fi
for size in "$@"; do
    case "$size" in
        1000000) cap=9991768 ;;
        10000000) cap=99991768 ;;
        100000000) cap=962243032 ;;
        *) echo "Unsupported size $size" >&2; exit 1 ;;
    esac
    trial "scale-$size" Study compact "$size" 331 "$cap"
    trial "individual-$size" Full "$size"
done
python3 "$here/verify.py" "$out" "$@"
