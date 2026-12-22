#!/usr/bin/env bash
set -eu
bash bench/run.sh "$@" ref &
ref=$!
bash bench/run.sh "$@" paired &
paired=$!
wait "$ref"
wait "$paired"
