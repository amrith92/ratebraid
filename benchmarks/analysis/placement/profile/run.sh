#!/usr/bin/env bash
# Launch from the temporary working directory built by ../run.sh setup.
set -euo pipefail
case "${1:-}" in
probe)
    gcc -Wall -O2 profile/events.c -o profile/events
    profile/events |tee profile/events.log
    gcc -Wall -O3 -march=native profile/chase.c -o profile/chase
    taskset -c "${CHASE_CPU:-7}" profile/chase >profile/chase.csv ;;
access)
    file=core/src/main/java/io/ratebraid/core/PackedLedger.java
    bash profile/count.sh base previous/$file
    bash profile/count.sh slide engine/$file ;;
jfr)
    for mode in base slide; do
        bash profile/record.sh "$mode"
        python3 profile/samples.py "$mode"
    done ;;
perf|pair|replicate|repeat-pairs) bash "profile/$1.sh" ;;
*) echo "Expected probe, access, jfr, perf, pair or repeat-pairs" >&2;exit 2 ;;
esac
