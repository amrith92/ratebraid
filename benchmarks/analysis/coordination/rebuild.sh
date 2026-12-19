#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
mkdir -p cert plan
g++ -Wall -O3 -std=c++17 floor.cpp -o floor -lgmpxx -lgmp
g++ -Wall -O3 -std=c++17 schedule.cpp -o schedule -lgmpxx -lgmp
find {new,hold,traffic,extra}/traces -name '*.bin' | xargs -P 6 -n 1 sh -c '
set -eu
name=$(basename "$0" .bin)
./floor "$0" "cert/$name.txt"
./schedule "$0" "plan/$name.txt"'
export OPENBLAS_NUM_THREADS=1
python3 verify.py >verify.log
python3 controls.py >controls.log
cat verify.log controls.log
