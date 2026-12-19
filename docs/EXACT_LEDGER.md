# Exact-first keyed storage

This is an opt-in experiment on the fixed-point conservation path. Keep the default for existing deployments until shadow traffic demonstrates that the error budget, memory and pause times are acceptable.

```java
var gate = RatebraidLimiter.builder()
    .withExactLedger(1_120_000)
    .withSketch(4, 20_000)
    .build();
var customer = gate.bind(new LimitPolicy("customer", 1, 1, 60));
long waitNanos = customer.checkNanos(keyHash, System.nanoTime());
var counters = gate.storageStats("customer");
```

Both builders accept these storage options. Exact slots override the old hot-cache capacity and enable the conservation ledger. Slots and row width are totals **per keyed policy**, divided among stripes. Pinned keys keep their scalar path. Use stable, well-distributed, trusted 64-bit key hashes. A hash alias is a shared identity.

## Storage protocol

1. Under the existing ordered stripe locks, look in two salted groups of up to 32 slots each. Each slot holds a full hash and virtual repayment deadline, plus fractional residue when needed. On a miss, apply the empty-grant floor and inherit any outstanding overflow estimate. A vacant slot alone says nothing about prior debt.
2. Prefer unused slots or reclaim only when the entire previously charged amount has refilled. Compare both parts of the deadline with the virtual clock. Where both groups have filled, prefer the group with more expired entries. Expiration is lazy. There is no background scan or access TTL.
3. Prepare every budget without committing. Reject the whole batch on any denial. On success recheck ownership of each proposed slot. A sibling may have claimed the vacancy or an expired resident. Spill the displaced proposal by raising every addressed cell to at least its prepared deadline. Never evict an indebted resident, clear shared cells on promotion, or charge the approximate table for an ordinary resident write.
4. Rebase exact and overflow timestamps together. A new quota generation starts with no available credit. Preserve the common starting floor on both hits and misses.

The invariant is that each key's stored debt bounds the debt implied by its own successful admissions. This permits false denials. Repeated misses can remain blocked even with free slots because a prior spill cannot be distinguished from a collision.

## Capacity and monitoring

For S slots, D rows and width W, the approximate primitive payload is
`(16 + 4f) S + ceil(S/32) + (8 + 4f) D W` bytes plus stripe rounding, arrays, locks and policy metadata. The flag f is 1 for fractional rates and leased keyed grants, otherwise 0. Allow for additional runtime, process and GC memory. Size for the peak number of different keys with unpaid debt, including simultaneous bursts. Count independent policies, JVMs and replicas separately.

Counters are cumulative, read one stripe at a time. Exact writes count successful resident commits including inserted keys. Expired reuses count replacements by a different key. Overflow writes include lost reservations. Denied misses include legitimate policy denials and conservative denials. Compare against an independent exact shadow before attributing them to storage. The optional mode omits frequency arrays, so keyed sketchEstimate contributes zero. isHot means resident and can include an expired key awaiting reuse.

## Verification and limits

Run core and API tests, then `lake build --wfail` in formal/lean and `bash formal/check-tlc.sh /absolute/path/tla2tools.jar` at the repository root. Storage.lean proves the per-key abstract envelope, including empty-grant changes. Storage.tla checks a three-key collision model and four deliberate violations. Neither verifies the JVM implementation or distributed ownership. ExactLedgerTest exercises arithmetic, grant changes, collisions, concurrent admissions, expiration and transactional composition.

Measure eligibility separately for trusted and anonymous users. Keep independent aggregate ceilings and isolated budgets where identity quality differs. A saturated overflow can suppress returning users after their slots expire. Very slow rates are rounded down to nano-permits per second. Rebase scans one stripe under its lock. Test these tails, heap growth, restarts and grant handoffs with real traffic before rollout.
