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

A stripe has one reserve set of 16 payload/deadline pairs per 512 ordinary groups. A signed byte counts physical rows per four homes, including expired rows awaiting reuse. Each bucket belongs to one reserve set so its count never exceeds 16. A zero count proves absence. A positive count requires scanning the set for the full payload before ordinary placement. A count shared with a different identity cannot authorize a grant.

1. Match in the reserve first. Renew an expired match in place or return the remaining wait.
2. Search both ordinary homes and applicable alternates. An existing live key yields a positive delay. Only exhausted placement yields the internal negative sentinel.
3. On exhaustion, install into an empty or expired reserve slot. Decrement the former route on reuse, then increment the new one. If all 16 rows are live, deny without changing any debit.
4. Time translation subtracts the same delta and rebuilds reserve counts. Clearing is safe only when all debt has elapsed or before use. The owner API does not clear live state.

With 105M ordinary slots and 64 stripes, each stripe has 51,270 groups and 101 reserve sets. The reserve provides 103,424 physical pairs. Rows and route bytes cost 2,475,136 bytes before object headers and array padding. Local exhaustion remains possible even when other sets have free capacity.

## Read overlap

`prefetch(farther, nearer)` issues opaque reads for the two future homes and the candidate payload words. It does not issue a permit or advance time. An owner can call `queue.drain(owner, limit, handler, 8)` to warm already published entries. The three-argument overload keeps hints off. An unsuccessful offer leaves the caller responsible for that request.

The window API snapshots up to 32 ready inputs, validates the owner and stages headers, then candidate rows. Only immutable addresses survive into commit. Admission rereads the relevant state in order, including changes by prior callbacks. A thrown callback stops the window. The caller must handle the unprocessed suffix. These read hints do not guarantee machine-level overlap or lower latency.

## Verification boundary

The Packed Lean module checks correspondence between live slots and abstract deadlines after admissible placement, advance and rebase. The miss lemma requires exhaustive coverage. The route lemmas check physical count replacement and visibility. The prefetch trace erases arbitrary read events and applies the previously verified execution-credit bound. For unit cost U, pending credits p and executed calls e, the bound is

```text
(p + e) U + remaining_final <= remaining_initial + earned_delta
```

The proof assumes serialized valid transitions and exact routing. Fixed.tla exercises a three-slot instance with four keys, two speculative reads, lazy expiration and rebase. Faults model lost sibling counts, stale authorization, reset without recount and overwrite on exhaustion. The models do not prove the Java memory model, every bit operation, fairness, delivery or crash recovery. FixedPlacementTest exercises real packed storage, reconstructs route counts and compares window retries with scalar results.

See [the experiment driver](../benchmarks/analysis/placement/README.md) for commands and [the measurements](../benchmarks/analysis/placement/results.md) for results.
