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
run PinnedDenial PinnedDenial success
run PinnedDenial PinnedDenialBrokenReuse Refinement
run PinnedDenial PinnedDenialBrokenSkipDrain Refinement
run PinnedDenial PinnedDenialBrokenIncludeEnd Refinement
run PinnedBucket PinnedBucket success
run PinnedBucket PinnedBucketBrokenCAS Refinement
run PinnedBucket PinnedBucketBrokenEarly Refinement
run PinnedBucket PinnedBucketBrokenStale Refinement
run Reclaim Reclaim success
run Reclaim ReclaimBrokenReplay Conservation
run Reclaim ReclaimBrokenPartial Conservation
run IncrementalPair IncrementalPair success
run IncrementalPair IncrementalPairBrokenEarlyRelease Atomic
run IncrementalPair IncrementalPairBrokenStaleProbe Atomic
run IncrementalPair IncrementalPairBrokenDoubleRefund Conservation
run Exhaustion Exhaustion success
run Exhaustion ExhaustionBrokenIncludeEnd Safe
run Exhaustion ExhaustionBrokenSkipPeer Safe
run Exhaustion ExhaustionBrokenDropResidue Safe
run PairOwnership PairOwnership success
run PairOwnership PairOwnershipBrokenEarlyRate Envelope
run PairOwnership PairOwnershipBrokenCopyCredit Conservation
run PairOwnership PairOwnershipBrokenDebitDenied Atomic
run SharedPair SharedPair success
run SharedPair SharedPairBrokenUnlockEarly Atomic
run SharedPair SharedPairBrokenStaleEpoch CurrentEpoch
run SharedPair SharedPairBrokenChargeDenied Conservation
run Combining Combining success
run Combining CombiningBrokenCancelClaim Ownership
run Combining CombiningBrokenWrongClaim Ownership
run Combining CombiningBrokenPartial Conservation
run CombiningSweep CombiningSweepGood success
run CombiningSweep CombiningSweepStale Ownership
run CombiningSweep CombiningSweepEarly Atomic
run CombiningSweep CombiningSweepRescan Bound
run SegmentedPair SegmentedPair success
run SegmentedPair SegmentedPairBrokenSpill Stored
run SegmentedPair SegmentedPairBrokenTime Stored
run AdaptivePages AdaptivePages success
run AdaptivePages AdaptivePagesSkipDebit Budget
run AdaptivePages AdaptivePagesPublishDirty Cleared
run AdaptivePages AdaptivePagesUseStaleHint Budget
run PairTail PairTail success
run PairTail PairTailEarlyKey Exclusive
run PairTail PairTailSkipSpill Stored
run PairTail PairTailLoseCount Counts
run PairTail PairTailLiveSweep Stored
bash ../pool/check.sh "$jar" "$evidence/pool"
