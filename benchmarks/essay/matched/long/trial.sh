#!/usr/bin/env bash
set -eu
clock=$1
seconds=$2
seed=$3
shift 3
pids=()
cpu=$((seed%4))
for arm in "$@";do
 out=extended/$arm-$clock-$seconds-$seed
 test ! -e "$out.csv"
 (if [[ $arm == compact ]]; then export EXTRA=compact;fi
 taskset -c "$((cpu+1))" sh long/run.sh Mix "$arm" "$clock" "$seconds" "$seed") > "$out.csv" 2>"$out.log" &
 pids+=($!)
 cpu=$(((cpu+1)%4))
done
exitcode=0
for p in "${pids[@]}";do wait "$p" || exitcode=1;done
date -u
exit $exitcode
