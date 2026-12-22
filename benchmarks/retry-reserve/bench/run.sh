#!/usr/bin/env bash
set -eu
export WORK="$W" CORE_CP="$CP"
n=$1
salt=$2
waves=$3
step=$4
arm=$5
export OVERLAY="$W/$arm"
case "$n" in
  1000000) side=64 ;;
  10000000) side=512 ;;
  100000000) side=4096 ;;
  *) exit 1;;
esac
if [[ $arm = ref ]];then side=0;fi
name="${OUT:-raw}/$n-$salt-$step-$arm"
bash bench/java.sh -Dside="$side" -Dsalt="$salt" Trial "$n" "$waves" "$step" > "$name.csv" 2> "$name.log"
