#!/usr/bin/env bash
# Run at the repository root. Exercise the isolated candidate on a disposable copy.
set -euo pipefail
here=$PWD
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
git archive HEAD | tar -x -C "$scratch"
cd "$scratch"
git apply --no-index "$here/benchmarks/combining/combine.patch"
cp "$here/benchmarks/combining/CombiningTest.java" core/src/test/java/io/ratebraid/core/
bash gradlew --max-workers=3 :core:check :api:test :gateway:test
