#!/usr/bin/env bash
set -euo pipefail
jar=$(realpath "$1")
here=$(cd "$(dirname "$0")" && pwd)
out="${2:-$here/../evidence/pool}"
mkdir -p "$out"
out=$(realpath "$out")
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cd "$here"
java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/safe" \
    -config Pool.cfg Pool.tla > "$out/Pool.log" 2>&1
grep -F 'Model checking completed. No error has been found.' "$out/Pool.log"
grep -F '0 states left on queue' "$out/Pool.log"
for pair in 'PoolBrokenRelease Conservation' 'PoolBrokenOwnership Isolation'; do
    read -r config invariant <<< "$pair"
    if java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/$config" \
        -config "$config.cfg" Pool.tla > "$out/$config.log" 2>&1; then
        echo "$config unexpectedly passed" >&2
        exit 1
    fi
    grep -F "Error: Invariant $invariant is violated." "$out/$config.log"
done

java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/segments" \
    -config Segments.cfg Segments.tla > "$out/Segments.log" 2>&1
grep -F 'Model checking completed. No error has been found.' "$out/Segments.log"
grep -F '0 states left on queue' "$out/Segments.log"
for pair in 'SegmentsBrokenMove Conservation' 'SegmentsBrokenOwnership Isolation'; do
    read -r config invariant <<< "$pair"
    if java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/$config" \
        -config "$config.cfg" Segments.tla > "$out/$config.log" 2>&1; then
        echo "$config unexpectedly passed" >&2
        exit 1
    fi
    grep -F "Error: Invariant $invariant is violated." "$out/$config.log"
done

for model in Rotation RotationEarly RotationSkip; do
    cmd=(java -Xmx512m -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/$model" -config "$model.cfg" Rotation.tla)
    if [[ "$model" = Rotation ]]; then
        "${cmd[@]}" > "$out/$model.log" 2>&1
        grep -F 'Model checking completed. No error has been found.' "$out/$model.log"
        grep -F '0 states left on queue' "$out/$model.log"
    else
        if "${cmd[@]}" > "$out/$model.log" 2>&1; then
            echo "$model unexpectedly passed" >&2
            exit 1
        fi
        grep -F 'Error: Invariant Conservation is violated.' "$out/$model.log"
    fi
done
for model in Fine FineEarly FineDropBank; do
    cmd=(java -Xmx512m -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/$model" -config "$model.cfg" Fine.tla)
    if [[ "$model" = Fine ]]; then
        "${cmd[@]}" > "$out/$model.log" 2>&1
        grep -F 'Model checking completed. No error has been found.' "$out/$model.log"
        grep -F '0 states left on queue' "$out/$model.log"
    else
        if "${cmd[@]}" > "$out/$model.log" 2>&1; then
            echo "$model unexpectedly passed" >&2
            exit 1
        fi
        grep -F 'Error: Invariant Conservation is violated.' "$out/$model.log"
    fi
done

for model in Ordered OrderedEarly OrderedPartial OrderedSkip OrderedOverwrite; do
    cmd=(java -Xmx512m -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/$model" -config "$model.cfg" Ordered.tla)
    if [[ "$model" = Ordered ]]; then
        "${cmd[@]}" > "$out/$model.log" 2>&1 || { tail -60 "$out/$model.log"; exit 1; }
        grep -F 'Model checking completed. No error has been found.' "$out/$model.log"
        grep -F '0 states left on queue' "$out/$model.log"
    else
        if "${cmd[@]}" > "$out/$model.log" 2>&1; then
            echo "$model unexpectedly passed" >&2
            exit 1
        fi
        invariant=Conservation
        if [[ "$model" = OrderedPartial ]]; then invariant=Atomicity; fi
        grep -F "Error: Invariant $invariant is violated." "$out/$model.log" || { tail -50 "$out/$model.log"; exit 1; }
    fi
done

for model in Blocks BlocksEarly BlocksPartial BlocksSkip BlocksAlias; do
    cmd=(java -Xmx512m -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/$model" -config "$model.cfg" Blocks.tla)
    if [[ "$model" = Blocks ]]; then
        "${cmd[@]}" > "$out/$model.log" 2>&1 || { tail -60 "$out/$model.log"; exit 1; }
        grep -F 'Model checking completed. No error has been found.' "$out/$model.log"
        grep -F '0 states left on queue' "$out/$model.log"
    else
        if "${cmd[@]}" > "$out/$model.log" 2>&1; then
            echo "$model unexpectedly passed" >&2
            exit 1
        fi
        invariant=Conservation
        if [[ "$model" = BlocksPartial ]]; then invariant=Atomicity; fi
        if [[ "$model" = BlocksAlias ]]; then invariant=Exclusive; fi
        grep -F "Error: Invariant $invariant is violated." "$out/$model.log" || { tail -50 "$out/$model.log"; exit 1; }
    fi
done

for model in Staged StagedEarly StagedPartial StagedStale; do
    cmd=(java -Xmx512m -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/$model" -config "$model.cfg" Staged.tla)
    if [[ "$model" = Staged ]]; then
        "${cmd[@]}" > "$out/$model.log" 2>&1 || { tail -60 "$out/$model.log"; exit 1; }
        grep -F 'Model checking completed. No error has been found.' "$out/$model.log"
        grep -F '0 states left on queue' "$out/$model.log"
    else
        if "${cmd[@]}" > "$out/$model.log" 2>&1; then
            echo "$model unexpectedly passed" >&2
            exit 1
        fi
        invariant=Conservation
        if [[ "$model" = StagedPartial ]]; then invariant=Atomicity; fi
        if [[ "$model" = StagedEarly ]]; then invariant=Visible; fi
        grep -F "Error: Invariant $invariant is violated." "$out/$model.log" || { tail -50 "$out/$model.log"; exit 1; }
    fi
done
