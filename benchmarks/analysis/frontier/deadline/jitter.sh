#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "${WORK:?set WORK to a compiled benchmark directory}"
mkdir -p jitter
for protect in false true; do
    taskset -c "${RENEW_CPUS:-0-3}" java -ea -Xms2g -Xmx4g -Xmn96m -XX:+UseSerialGC \
        -cp 'bin:lib/*' -Ddays="${DAYS:-2}" -Djitter=true -Dprotect="$protect" LongRun \
        >"jitter/$protect.csv" 2>"jitter/$protect.log"
done
python3 "$here/jitter.py" jitter "${DAYS:-2}"
