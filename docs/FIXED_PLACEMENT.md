# Fixed placement for owner-local admission

The experimental FIXED layout retains the two aligned home headers and six regional alternatives. If every applicable slot is busy, the request can use a small exact reserve. A grant never displaces a live debit. This relaxes the previous single-primary objective. Two independent addresses allow the owner to access both homes without computing a victim's home on an insertion path.

Use one static burst-one policy with a representable period, one safely published instance per quota domain and stable Java thread ownership. A key is the supplied 64-bit identity. Upstream hash collisions conflate identities. There is no process failover protocol or durable state. Use one trusted monotonic clock domain. A delayed queue charges at its supplied timestamp clamped to the stripe clock. Limiting the timing of downstream executions would require separate enforcement.

```java
var policy = new LimitPolicy("daily", 1.0 / 86400, 1, 1);
var ledger = new OwnedAdmission(policy, 105_000_000,
        OwnedAdmission.Layout.FIXED, ownerThreads);
// On ownerThreads[ledger.ownerIndex(key)], run the callback only on a grant.
long retry = ledger.dispatchNanos(key, now, requestId, handler);
```

The scalar method is the preferred entry point. A positive result indicates a denial. When denied for lack of capacity the retry interval is a hint. Another identity can occupy the next free slot. The granted debit survives a throwing callback.

## Reserve and routing

A stripe has one reserve set of 16 payload/deadline pairs per 512 ordinary groups. Bit 63 of each home descriptor indicates whether at least one physical row in its reserve set belongs to that home. This includes expired rows until reused. The owner loads both primary descriptors and scans the reserve only when the first is marked. The payload is exact in that stripe.

1. Renew an expired match or return the remaining wait. Never treat a marker as membership.
2. Search both ordinary homes and applicable alternates. An existing live key yields a positive delay. Only exhausted placement yields the internal negative sentinel.
3. Install into an empty or expired reserve slot. When retiring a row, clear its previous home mark only if none of the other 15 rows still belong to that home. Mark the new home. If all rows are live, deny without changing any debit.
4. Translation removes all marks, subtracts a common delta, and rebuilds the marks from surviving physical rows. No admission or callback may run inside that transition.

With 105M ordinary slots across 64 stripes, each stripe has 51,270 groups and 101 reserve sets. The reserve uses 103,424 physical pairs occupying 1,654,784 bytes before array and object overhead. Removing the previous 820,352 bytes of routing arrays saves about 0.0082 B per identity. Exhaustion remains local.

## Reading and publishing a row

The fixed plan keeps the selected descriptor from the current decision. A regional link change can affect a source group only. The inverse regional rotation always chooses a group different from the selected destination. Only the owning thread can mutate this stripe and no callback intervenes. These conditions allow reuse of the descriptor. Other layouts reload at commit. Speculatively read words never enter the plan.

For 34 key bits and 47 deadline bits the writer combines the two fields in a single 81-bit operation over two or three adjacent array words. The first and final words preserve adjacent row bits. The 8-bit tag and 4-bit side field remain in the aligned header. Other geometries retain generic field writes. The combined write requires owner isolation and provides no atomic multi-word publication to other threads.

## Deadline encoding

Let M be two raised to the deadline width. Each row stores deadline d modulo M. The group origin b satisfies b ≤ d < b + M. Decode by adding ((raw − b) mod M) to b. Bit 63 is always excluded from the origin. An ordered group may advance b to a grid point at or below its oldest deadline when the new deadline still fits. All previous deadlines decode identically. An unordered group or long gap uses a sweep that clamps only expired deadlines to a grid point no later than the clock. A global clock translation decodes and rewrites every occupied row. Relative ordering of already paid rows can differ from the preceding implementation, changing placement and spill counts.

## Read overlap

`prefetch(farther, nearer)` issues opaque reads for the two future homes and the candidate payload words. It does not issue a permit or advance time. An owner can call `queue.drain(owner, limit, handler, 8)` to warm already published entries. The three-argument overload keeps hints off. An unsuccessful offer leaves the caller responsible for that request.

The window API snapshots up to 32 ready inputs, validates the owner and stages headers, then candidate rows. Only immutable addresses survive into commit. Admission rereads the relevant state in order, including changes by prior callbacks. A thrown callback stops the window. The caller must handle the unprocessed suffix. These read hints do not guarantee machine-level overlap or lower latency.

## Verification boundary

The Packed Lean module checks correspondence between live slots and abstract deadlines after admissible placement, advance and rebase. The miss lemma requires exhaustive coverage. The route lemmas check physical count replacement and visibility. The prefetch trace erases arbitrary read events and applies the previously verified execution-credit bound. For unit cost U, pending credits p and executed calls e, the bound is

```text
(p + e) U + remaining_final <= remaining_initial + earned_delta
```

The proof assumes serialized valid transitions and exact routing. Marked.tla exercises a three-slot instance with four keys, two speculative reads, lazy expiration and rebase. Faults model lost sibling marks, stale authorization, reset without rebuilding markers and overwrite on exhaustion. The Lean residue lemmas preserve live deadlines through a slide or sweep. The Z3 runner checks the 81-bit store, side field, masked timestamps and isolation of the marker from the other fields. The models do not prove the Java memory model, fairness, delivery or crash recovery. FixedPlacementTest exercises real packed storage, reconstructs exact home markers and compares window retries with scalar results.

See [the experiment driver](../benchmarks/analysis/placement/README.md) for commands, [the owner profile](../benchmarks/analysis/placement/profile/results/measurements.md) for current results and [the original measurements](../benchmarks/analysis/placement/results.md) for the baseline.

## Diagnostic first-word reads

The placement driver can build two additional variants without changing the default layout. The first requests a speculative opaque read and discards it. The second keeps one word of the currently preferred slot and uses it only in the 81-bit insertion path. Any better candidate supersedes both the slot and saved word. A renewal always reloads. If the origin changes, a sweep may have changed the preceding slot, so the writer reloads. A time that cannot fit under the old base must have a different base once it fits. Without that transition or a competing writer, the previous slot's low prefix is unchanged. Regional routing writes affect only the header. The firstWordCurrent lemma assumes these serialization and fit conditions. The bit-vector checks verify that an unchanged low prefix suffices for the combined write for all 64 offsets.
