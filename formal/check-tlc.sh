#!/usr/bin/env bash
# Usage: bash formal/check-tlc.sh /absolute/path/tla2tools.jar [evidence-dir]
set -euo pipefail
jar=$(realpath "$1")
evidence=$(realpath -m "${2:-formal/evidence}")
mkdir -p "$evidence"
cd "$(dirname "$0")/tla"
meta=$(mktemp -d)
trap 'rm -rf "$meta"' EXIT
run() {
    local module=$1 config=$2 expected=$3
    local log="$evidence/$config.log"
    local status=0
    java -XX:+UseParallelGC -Xmx2g -jar "$jar" -workers 2 \
        -metadir "$meta/$config" -config "$config.cfg" "$module.tla" \
        > "$log" 2>&1 || status=$?
    cat "$log"
    if [[ "$expected" == success ]]; then
        test "$status" -eq 0
        grep -Fq "Model checking completed. No error has been found." "$log"
    else
        test "$status" -ne 0
        grep -Fq "Invariant $expected is violated." "$log"
    fi
}
run Composition Composition success
run Escrow Escrow success
run Composition CompositionBroken AtomicDecision
run Escrow EscrowBrokenTransfer LocalConservation
run Escrow EscrowBrokenIsolation RegionalEntitlement
run EscrowGate EscrowGate success
run EscrowGate EscrowGateBrokenDrain Conservation
run EscrowGate EscrowGateBrokenPublish Conservation
run Incremental Incremental success
run Incremental IncrementalBrokenDrain Conservation
run Incremental IncrementalBrokenRefund Conservation
run Storage Storage success
for failure in evict forget lose overwrite; do
    run Storage "StorageBroken$failure" DebtPreserved
done
run Packed Packedgood success
run Packed Packedsticky Recovery
for failure in replace forget down; do
    run Packed "Packed$failure" Safety
done
run Routing Routinggood success
run Routing Routingpremature Conservation
run Routing Routingleak Directory
run Routing Routingabort Directory
run Locality Localitygood success
run Locality Localityearly Conservation
run Locality Localitystale Conservation
run Regional Regionalgood success
run Regional Regionalstale Conservation
run Regional Regionalwrong Conservation
run Regional Regionalclear Conservation
run Owner Ownergood success
for fault in split stale forget;do
    run Owner "Owner$fault" Conservation
done
run Primary Primarygood success
for fault in under full skip move;do
    run Primary "Primary$fault" Conservation
done
run Fixed Fixedgood success
for fault in lose reset stale overwrite;do
    run Fixed "Fixed$fault" Conservation
done
run Marked Markedgood success
for fault in lose reset stale overwrite;do
    run Marked "Marked$fault" Conservation
done
run Pipeline Pipelinegood success
run Pipeline Pipelinewinner ExactHead
run Pipeline Pipelinesweep ExactHead
run Pipeline Pipelinealias Conservation
run Pipeline Pipelineauthorize Conservation
run Staged Stagedgood success
for fault in stale skip release;do
    run Staged "Staged$fault" Refinement
done
run Three Threegood success
for fault in collision release stale reserve translation;do
    run Three "Three$fault" Conservation
done
run Routed Routedgood success
run Routed Routedsticky Exact
for fault in early lose reset overwrite;do
    run Routed "Routed$fault" Conservation
done
run Goodput Goodputgood success
for fault in free forget leak phantom;do
    run Goodput "Goodput$fault" Conservation
done
run Survival Survivalgood success
for fault in remint stale replay foreign overdraw free burn;do
    run Survival "Survival$fault" Conservation
done
run Incident Incidentgood success
for fault in lose late duplicate floor leak;do
    run Incident "Incident$fault" Conservation
done
run Deadline Deadlinegood success
for fault in lose overspend regrant;do
    run Deadline "Deadline$fault" Conservation
done
