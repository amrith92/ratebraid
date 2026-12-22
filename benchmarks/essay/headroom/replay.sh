#!/usr/bin/env bash
# Run from headroom/ after preparing the archived matched/ dependencies.
set -eu
here=$(pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/src" "$work/compact"
cp ../matched/{core.jar,yaml.jar,build.sh,run.sh} "$work/"
cp ../matched/src/*.java "$work/src/"
cp ../matched/compact/*.java "$work/compact/"
mkdir -p fresh
cd "$work"
# The only change to Mix is to make its 10 MB constant configurable.
sed -i 's/CAP=10_000_000/CAP=Long.parseLong(System.getenv("CAP_BYTES"))/' src/Mix.java
sh build.sh
pids=()
run_arm() {
  local label=$1 arm=$2 budget=$3 cpu=$4
  local path="$here/fresh/$label"
  test ! -e "$path.csv"
  (export CAP_BYTES=$budget
   unset EXTRA
   if [[ $arm == compact ]];then export EXTRA=compact;fi
   taskset -c "$cpu" sh run.sh Mix "$arm" ns 64 331) >"$path.csv" 2>"$path.log" &
  pids+=($!)
}
run_arm compact compact 10000000 4
run_arm dense10 dense 10000000 1
run_arm denseFloor dense 14130953 2
run_arm dense145 dense 14500000 3
status=0
for p in "${pids[@]}";do wait "$p" || status=1;done
exit "$status"
