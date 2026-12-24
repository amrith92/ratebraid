#!/usr/bin/env bash
# Run with Lean 4.19.0 on PATH. Keep generated objects outside the source tree.
set -euo pipefail
cd "$(dirname "$0")"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
export LEAN_PATH="$out"
lean --version
for file in Weighted Delay Joint Regret Hybrid Suppression Peers; do
  echo "Checking $file"
  if grep -En '^[[:space:]]*(axiom|constant)[[:space:]]' "$file.lean"; then exit 1; fi
  lean -DwarningAsError=true -o "$out/$file.olean" "$file.lean" | tee "$out/$file.log"
  if grep -q 'sorryAx' "$out/$file.log"; then exit 1; fi
done
