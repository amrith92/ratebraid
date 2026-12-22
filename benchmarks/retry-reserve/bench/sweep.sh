#!/usr/bin/env bash
set -eu
for arm in ref paired;do bash bench/run.sh 10000000 17 2 64 "$arm";done
for salt in 17 31 73;do
  for step in 0 64 1;do
    if [[ $step == 64 && $salt == 17 ]];then continue;fi
    for arm in ref paired;do bash bench/run.sh 1000000 "$salt" 4 "$step" "$arm";done
  done
done
