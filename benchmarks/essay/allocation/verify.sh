#!/usr/bin/env bash
set -eu
: "${WORK:?choose a temporary directory for the compiled checks}"
: "${CORE_CP:?Ratebraid core runtime classpath}"
: "${RB_REPO:?checkout of Ratebraid at the recorded revision}"
bash compile.sh
python3 proof/allocation.py
python3 proof/authority.py
java -cp "$WORK/bin:$CORE_CP" Safety
python3 test_server.py
python3 "$RB_REPO/formal/compacting/staged_bytecode.py" "$CORE_CP"
python3 ../quotient/proof/interleave.py
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cp ../quotient/proof/check.py "$tmp/"
python3 "$tmp/check.py"
