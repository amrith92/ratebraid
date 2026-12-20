#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../../../.." && pwd)
work=${WORK:?set WORK to an empty writable directory}
mkdir -p "$work"/{bin,raw,checks}
cd "$work"
bench="$repo/benchmarks/analysis/placement/bench"
cp "$bench/dependencies.sha256" .
bash "$bench/fetch.sh"
find "$repo"/{api,core}/src/main/java -name '*.java' >sources
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -cp "$(printf '%s:' lib/*.jar)" \
    -d bin @sources "$here"/../../Scale.java "$here"/*.java
jvm=(java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xms200m -Xmx4g -Xmn96m -cp 'bin:lib/*')
"${jvm[@]}" AuditTrial >raw/audit.csv 2>checks/audit.log
for steady in true false;do
    taskset -c "${RENEW_CPUS:-0-3}" "${jvm[@]}" -Dsteady=$steady RenewalTrial \
        >raw/renew-$steady.csv 2>checks/renew-$steady.log
done
for arm in control bounded wide short repeat middle; do
    case $arm in
        control|repeat) flags=(-Dmode=control) ;;
        bounded) flags=(-Dmode=bounded) ;;
        middle) flags=(-Dmode=middle -Dcap=128 -Dage=100000) ;;
        wide) flags=(-Dmode=wide -Dcap=256 -Dage=9223372036854775807) ;;
        short) flags=(-Dmode=short -Dcap=32 -Dage=9223372036854775807) ;;
    esac
    taskset -c "${CPUS:-0-2}" "${jvm[@]}" "${flags[@]}" LatencyTrial >raw/$arm.csv 2>checks/$arm.log
done
python3 -B "$here/summarize.py" .
