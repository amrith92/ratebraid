#!/usr/bin/env bash
set -euo pipefail
jarfile=$(realpath "$1")
cd "$(dirname "$0")"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
javac --release 17 -proc:none -cp "$jarfile" -d "$tmp" PairReplay.java Footprint.java
echo 'Premain-Class: io.ratebraid.core.Footprint' >"$tmp/manifest"
jar cfm "$tmp/agent.jar" "$tmp/manifest" -C "$tmp" io/ratebraid/core/Footprint.class
graph=("-javaagent:$tmp/agent.jar")
for module in java.lang java.lang.invoke java.lang.ref java.util java.util.concurrent java.util.concurrent.atomic java.util.concurrent.locks java.math java.time java.io java.security; do
    graph+=("--add-opens=java.base/$module=ALL-UNNAMED")
done
arms=(mirror packed isolated packed-escrow sparse mirror-escrow packed-fit mirror-wide)
echo arm,seed,phase,offers,grants,oracle,legalDenied,protectedGrants,protectedOracle,p99Ns,p999Ns,grantP99Ns,maintenanceNs,releasedPages,mapped,live,reachableBytes
for i in {0..8}; do
    args=()
    mode=timing
    if (( i == 8 )); then
        args=("${graph[@]}")
        mode=graph
    fi
    for j in {0..7}; do
        java -Xms256m -Xmx256m -XX:+UseSerialGC "${args[@]}" -cp "$tmp:$jarfile" \
          io.ratebraid.core.PairReplay "${arms[$(((i+j)%8))]}" "$((711+i))" "$mode"
    done
done
