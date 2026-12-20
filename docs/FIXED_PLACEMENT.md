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

In FIXED, WORDS, PIPELINED and BLOCKED a stripe has one reserve set of 16 payload/deadline pairs per 512 ordinary groups. Bit 63 of each home descriptor indicates whether at least one physical row in its reserve set belongs to that home. This includes expired rows until reused. The owner loads both primary descriptors and scans the reserve only when the first is marked. The payload is exact in that stripe.

1. Renew an expired match or return the remaining wait. Never treat a marker as membership.
2. Search both ordinary homes and applicable alternates. An existing live key yields a positive delay. Only exhausted placement yields the internal negative sentinel.
3. Install into an empty or expired reserve slot. When retiring a row, clear its previous home mark only if none of the other 15 rows still belong to that home. Mark the new home. If all rows are live, deny without changing any debit.
4. Translation removes all marks, subtracts a common delta, and rebuilds the marks from surviving physical rows. No admission or callback may run inside that transition.

With 105M ordinary slots across 64 stripes, each stripe has 51,270 groups and 101 reserve sets. The reserve uses 103,424 physical pairs occupying 1,654,784 bytes before array and object overhead. Removing the previous 820,352 bytes of routing arrays saves about 0.0082 B per identity. Exhaustion remains local.

## Reading and publishing a row

The fixed plan keeps the selected descriptor from the current decision. A regional link change can affect a source group only. The inverse regional rotation always chooses a group different from the selected destination. Only the owning thread can mutate this stripe. A staged plan is invalidated if a callback touches its stripe. These conditions allow reuse of the descriptor. The prefetch API discards speculative values.

In FIXED, for 34 key bits and 47 deadline bits the writer combines the two fields in a single 81-bit operation over two or three adjacent array words. The first and final words preserve adjacent row bits. The 8-bit tag and 4-bit side field remain in the aligned header. Other geometries retain generic field writes. The combined write requires owner isolation and provides no atomic multi-word publication to other threads.

## Deadline encoding

Let M be two raised to the deadline width. Each row stores deadline d modulo M. The group origin b satisfies b ≤ d < b + M. Decode by adding ((raw − b) mod M) to b. Bit 63 is always excluded from the origin. An ordered group may advance b to a grid point at or below its oldest deadline when the new deadline still fits. All previous deadlines decode identically. An unordered group or long gap uses a sweep that clamps only expired deadlines to a grid point no later than the clock. A global clock translation decodes and rewrites every occupied row. Relative ordering of already paid rows can differ from the preceding implementation, changing placement and spill counts.

## Read overlap

`prefetch(farther, nearer)` issues opaque reads for the two future homes and the candidate payload words. It does not issue a permit or advance time. An owner can call `queue.drain(owner, limit, handler, 8)` to warm already published entries. The three-argument overload keeps hints off. An unsuccessful offer leaves the caller responsible for that request.

The original `dispatchWindowNanos` API snapshots up to 32 ready inputs, validates the owner and stages headers, then candidate rows. Only immutable addresses survive into commit. Admission rereads the relevant state in order, including changes by prior callbacks. A thrown callback stops the window. The caller must handle the unprocessed suffix. These read hints do not guarantee machine-level overlap or lower latency.

## Verification boundary

The Packed Lean module checks correspondence between live slots and abstract deadlines after admissible placement, advance and rebase. The miss lemma requires exhaustive coverage. The route lemmas check physical count replacement and visibility. The prefetch trace erases arbitrary read events and applies the previously verified execution-credit bound. For unit cost U, pending credits p and executed calls e, the bound is

```text
(p + e) U + remaining_final <= remaining_initial + earned_delta
```

The proof assumes serialized valid transitions and exact routing. Marked.tla exercises a three-slot instance with four keys, two speculative reads, lazy expiration and rebase. Faults model lost sibling marks, stale authorization, reset without rebuilding markers and overwrite on exhaustion. The Lean residue lemmas preserve live deadlines through a slide or sweep. The Z3 runner checks the 81-bit store, side field, masked timestamps and isolation of the marker from the other fields. The models do not prove the Java memory model, fairness, delivery or crash recovery. FixedPlacementTest exercises real packed storage, reconstructs exact home markers and compares window retries with scalar results.

See [the experiment driver](../benchmarks/analysis/placement/README.md) for commands, [the owner profile](../benchmarks/analysis/placement/profile/results/measurements.md) for current results and [the original measurements](../benchmarks/analysis/placement/results.md) for the baseline.

## Diagnostic first-word reads

The placement driver can build two additional variants without changing the default layout. The first requests a speculative opaque read and discards it. The second keeps one word of the currently preferred slot and uses it only in the 81-bit insertion path. Any better candidate supersedes both the slot and saved word. A renewal always reloads. If the origin changes, a sweep may have changed the preceding slot, so the writer reloads. A time that cannot fit under the old base must have a different base once it fits. Without that transition or a competing writer, the previous slot's low prefix is unchanged. Regional routing writes affect only the header. The firstWordCurrent lemma assumes these serialization and fit conditions. The bit-vector checks verify that an unchanged low prefix suffices for the combined write for all 64 offsets.

## Independent payload stores

Select `OwnedAdmission.Layout.WORDS` in the example above for the experimental split layout. All stripes must have a 43-bit address suffix and a 47-bit deadline. An incompatible geometry throws at construction. The same routing, owner restrictions, callback order, windows and exact reserve apply. There is no live state conversion. Construct an empty ledger only when no outstanding debt can be forgotten.

| Per 32-slot group | Contents |
| --- | --- |
| Header bytes 0–31 | Eight low address bits per slot |
| Header bytes 32–39 | Route counts, occupancy and FIFO state, aligned origin, reserve mark |
| Header bytes 40–47 | Low 32 bits hold address bit 9 for each slot. High 32 bits cache FIFO deadline bits 15–46 |
| Header bytes 48–63 | Address bit 8 and three placement bits per slot |
| One short per slot | Address bits 10–25 |
| One long per slot | Deadline bits 0–46 and address bits 26–42 |

Byte ranges refer to native-order fields. A fresh write assigns a short and a long without loading either previous payload or preserving a neighbor's bits. The two arrays can require distinct cache lines. Header fields still share words. The next FIFO head is read when needed. A clock sweep may update a row's deadline while preserving its own key. No operation grants concurrent writers access to one stripe.

Each represented deadline lies in the half-open range from its group's origin to that origin plus 2^47 ns. The origin lies on a 2^40 ns grid. Truncating to a multiple of 32,768 ns keeps the cached value in that same range. Lifting the upper bits therefore recovers the floor. Distinct buckets preserve order. For comparisons in the same bucket the ledger reads the exact row. A slide uses the same grid floor for either value. A global clock translation rebuilds ordered full-group caches after rewriting deadlines. On ordinary exhaustion the ledger recomputes the exact minimum over at most 256 slots before attempting the reserve. That extra work matters under saturation.

See [measurements, checks and limitations](../benchmarks/analysis/placement/word-results/report.md).

## Early FIFO reads and aligned payloads

`OwnedAdmission.Layout.PIPELINED` is an opt-in experiment for the same static geometry as WORDS. Each of the 64 stripes owns another direct buffer. Allow at least 1,260,019,584 bytes of direct buffer memory for the 105M-slot example, plus headroom for other allocations. The direct memory limit applies independently of Java heap availability. Only initialize on a clean quota domain. Switching layouts while debt is outstanding requires migration that this API does not provide.

Five aligned 64-byte lines contain the 32 independent 64-bit words and 32 independent 16-bit words of one group. The lines contain 6, 7, 6, 7 and 6 long fields. The two seven-row lines each have room for four short fields. Six shorts use the spare space on the other lines. All 320 bytes belong to a field and no field crosses a line. This places 26 of the 32 pairs together. The logical bit allocation, exact retry fallback and header remain those of WORDS.

The single owner can fetch the successor word after choosing a provisional full FIFO victim. This starts before any remaining membership checks. Each better eligible candidate replaces the saved index and word. Resident hits use the normal denial or renewal path. Publication uses the saved value only for a full ordered replacement whose successor index matches and whose new timestamp fits the original origin. It always reloads after entering the slide path, since a sweep can change the saved value. An append or a renewal cannot consume a stale plan. The successor is distinct from the row being replaced, including at wrap. The only information taken from it is the next cached deadline. The read conveys no permission to grant.

The [pipeline measurements](../benchmarks/analysis/placement/pipeline-results/report.md) include speculative reads, two separate ablations and two benchmark-only variants. Keep the original WORDS control when evaluating a deployment.

## Aligned payloads with split tail rows

`OwnedAdmission.Layout.BLOCKED` is an opt-in experiment using the same direct memory allowance as PIPELINED. Start with an empty quota domain. Keep the single-owner rules and stable stripe mapping. The scalar path reads a successor only when needed. An exact comparison can still require a payload read, and a tie in the cached deadline always requires exact refinement.

Each 32-row group has a separate 64-byte header and five aligned 64-byte payload lines. In each payload line, bytes 0 through 47 hold six longs, bytes 48 through 59 hold their six shorts and bytes 60 through 63 hold part of a tail row. For rows zero through 29, a long and its fragment always fit on one line. Every sixth successor can cross the boundary.

| Row | 16-bit fragment | Low 32 bits after rotation | High 32 bits after rotation |
| --- | ---: | ---: | ---: |
| 30 | 188 | 124 | 316 |
| 31 | 190 | 60 | 252 |

Offsets are bytes relative to the group payload. Rotating the 64-bit value left by 17 puts deadline bits 15 through 46 in the high half. A FIFO advance into either tail row can read those bits in one aligned access. Full comparison, clock translation and exact expiration refinement use the reconstructed row. Every byte has one owner and no two payload fields share a word that must be updated together. The owner completes all stores before publishing a result or invoking a callback. Concurrent observation of an in-progress row is unsupported.

See the [100M measurements and proof scope](../benchmarks/analysis/placement/block-results/report.md) for the costs of the extra addressing, tail splits and unchanged headers.

## Single-home routing experiment

`OwnedAdmission.Layout.ROUTED` uses BLOCKED payloads, 64 stripes, a 43-bit suffix, a 47-bit deadline and one stable owner per stripe. It changes placement. Start only on an empty quota domain. Switching from another layout while debts are outstanding would require migration. The scalar calls are supported. Three ready requests fall back to scalar execution. The general staged API rejects this layout. The ordinary window API treats speculative reads as hints and performs a fresh scalar check per request. See the [benchmark and verification report](../benchmarks/analysis/placement/route-results/report.md).

Each identity has one home and seven distinct alternatives. Bits 0–31 of the home descriptor replace the old regional counts. Each bit identifies a choice, a low suffix bucket and a nonzero rotation. The rotation is constant within a stripe. Add it modulo the group count to reach the destination, or subtract it to recover the home. The full suffix and destination choice identify the exact address as the home is recoverable. Neither the short tag nor the route bit proves identity.

| Choice | Buckets | Descriptor bits |
| --- | ---: | --- |
| 1 and 2 | 8 each | 0–7 and 8–15 |
| 3, 4 and 5 | 4 each | 16–19, 20–23 and 24–27 |
| 6 and 7 | 2 each | 28–29 and 30–31 |

A set bit means at least one occupied physical row belongs to that route, including expired rows until overwritten. On replacement the owner scans the destination's choice nibbles and checks matching tag buckets, excluding the victim. Clear the old bit only when its final witness is removed. A replacement on the same route retains the bit. No reference counter can overflow. Every rotation is nonzero, so updating the source cannot overwrite the chosen destination descriptor.

A clear reserve mark, an exact home miss, an eligible home slot and seven clear route bits let the owner skip every alternate lookup. If any route is marked, the owner still checks that route even after finding room. An expired victim in an alternate can require another header update at commit. Refinement against the full deadline is mandatory for a coarse tie. A full unordered group or a truncated final group uses an exact scan. Earliest retry on exhaustion is computed across all eight destinations and the reserve.

ROUTED allocates 96 reserve pairs per 512 groups. Other fixed layouts retain 16. A spare high bit marks a reserve payload that has ever been written, including payload zero. New rows use first fit. A marked reserve lookup can therefore stop at the first never-written row. Clock translation can clear a deadline inside that prefix and leaves the writer bit intact. Only a full reset clears the prefix. The permutation masks out the high bit before computing the home. Each reserve pair retains a full deadline and an exact stripe-local payload.

## Experimental ordered staging

Use `OwnedAdmission.Layout.WORDS`, `BLOCKED` or `FIXED` with a single owner per stripe. Arrays hold up to 32 already available requests for one owner. Each retry is zero on admission and positive on denial. The owner may also use `checkStagedNanos(keys, times, retries, n)` without callbacks. Never wait for a full batch.

```java
// When the owner has arrays of ready requests
ledger.dispatchStagedNanos(keys, times, ids, retries, n, handler);

// When the owner is draining one ingress lane instead
int handled = queue.drainStaged(ownerIndex, 64, handler, 8);
```

The owner reads both home descriptors for the earliest request on each stripe before computing tentative decisions. It commits requests in input order. A successor on the same stripe becomes eligible only after its predecessor commits. Scalar calls during a callback invalidate any tentative result for the affected stripe. Nested windows and recursive drains of the same lane are rejected. A throwing callback consumes that one decision. The unprocessed suffix has no clock or quota effect and remains queued for a later drain. Callers using arrays must track completed callbacks themselves.

Keep scalar WORDS for latency-sensitive traffic. [The measurements](../benchmarks/analysis/placement/staged-results/report.md) cover the memory cost, model assumptions, request latency and backpressure.

## Three ready requests

`OwnedAdmission.dispatchThreeNanos(keys, times, ids, retries, offset, handler)` consumes three ready entries for one owner. The output delay for each entry goes to the same array index. `checkThreeNanos(keys, times, retries, offset)` performs the same ordered checks without callbacks. The methods validate all bounds and ownership and snapshot the inputs before the first decision. Handle a short tail with scalar calls. For an ingress queue, `queue.drainThree(owner, limit, handler)` handles the tail immediately and never waits for a third arrival.

On WORDS, BLOCKED and FIXED, three distinct stripes allow six descriptor reads before the first decision. No plan is prepared for the suffix. Clock advancement, tag verification, payload access and commit occur for one request at a time. A marked primary home or possible clock translation forces fresh scalar lookup for that request. Local exhaustion uses the same exact reserve insertion and retry logic as scalar. A stripe collision anywhere in the triple or an unsupported layout sends the entire triple through scalar admission.

A callback can make a scalar call on the same ledger. It invalidates the pending observation for that stripe before changing its state. A further window on the same fixed owner and a recursive drain of the same lane are rejected. Each queued entry is removed after the decision and before the user's callback. An exception leaves the committed prefix in place. The queue retains all later entries. For arrays, track completed decisions in the handler.

The three-way method is opt-in. See the [100M churn report](../benchmarks/analysis/placement/three-results/report.md) for performance and proof limits.
