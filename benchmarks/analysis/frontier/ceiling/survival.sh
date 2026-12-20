#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../../.." && pwd)
work=${WORK:?set WORK to an empty writable directory}
mkdir -p "$work"/{bin,raw,checks}
cd "$work"
cp "$here"/../../placement/bench/dependencies.sha256 .
bash "$here"/../../placement/bench/fetch.sh
find "$repo"/{api,core}/src/main/java -name '*.java' >sources
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -cp "$(printf '%s:' lib/*.jar)" \
    -d bin @sources "$here"/../Scale.java "$here"/*.java
jvm=(java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xms200m -Xmx4g -Xmn96m -cp 'bin:lib/*')
taskset -c "${CORE:-2}" "${jvm[@]}" PolicyReplay >raw/policy.csv 2>checks/policy.log
for arm in protected unreserved fixed repeat; do
    case "$arm" in
        protected|repeat) flags=(-Dsurvival=true -Dreserve=85) ;;
        unreserved) flags=(-Dsurvival=true -Dreserve=0) ;;
        fixed) flags=(-DservicePeriod=1400100) ;;
    esac
    taskset -c "${CPUS:-0-2}" "${jvm[@]}" -Dsoak=true "${flags[@]}" QueueTrial \
        >"raw/$arm.csv" 2>"checks/$arm.log"
done
python3 -B "$here/survival.py" .
