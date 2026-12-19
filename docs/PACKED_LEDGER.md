# Packed identity ledger

Experimental on the conservation path. Both builders support the following configurations for keyed policies. Pinned policies retain scalar storage. All sizes are per policy per process. A packed ledger ignores sketch dimensions for storage. The last explicit choice between packed and sketch-backed exact storage wins.

```java
// Exact identities, full precision of the fixed-point policy, no retention hint.
var minimal = RatebraidLimiter.builder().withPackedLedger(106_000_000, 0, false).build();

// An optional half-interval hold and two 12-bit-per-slot history epochs.
var recurring = RatebraidLimiter.builder().withPackedLedger(112_000, 0, 50, 12).build();
```

## Parameters

1. Positive exact-slot budget, split across at most 64 stripes. Each stripe has groups of up to 32 slots. The builder uses fewer stripes for small budgets. Measure at the target cardinality and concurrency.
2. Zero retains the existing fixed-point clock precision. Positive ticks per permit must divide one billion. Rounding a fully repaid anchor upward costs less than one tick of additional credit. For a daily rate and 1,000 ticks, this can delay a refill by almost 86.4 seconds. Use zero unless the policy has an explicit timing tolerance.
3. The Boolean shortcut selects 25 percent grace for true, zero for false. The integer overload takes 0 through 100 percent of one permit interval. A protected key can use its own slot on repayment. Unrelated keys must wait for grace to expire before replacing it.
4. Optional history bits per slot per epoch, 0 through 32. Two rotating Bloom filters record successful admissions. Each epoch spans 1.5 permit intervals in credit time. A match after repayment can grant retention on an accepted write. It cannot authorize admission. Zero disables the filters. Nonzero requires grace. False positives or frequent attackers can consume available space. Isolate separate trust classes with independently enforced budgets.

## Invariants and implementation

The low bits of the reversible key mix select the stripe. In the general layout, a choice-specific permutation produces an address. For G groups and b address bits, the group is floor(address × G / 2ᵇ). Store the choice and the bottom b − floor(log₂ G) bits of the address. A group spans at most one suffix period. Pair the suffix with the block containing the group's lower boundary and add one period if the result precedes the group. Inverting the choice permutation recovers the original payload and its home. Together with the stripe this identifies the original 64-bit key hash. Small tables can store the whole hash and recompute the primary groups. Application-level hash aliases are one identity. This in-memory format is incompatible with previous packed tags.

One byte per tag lives in a separate array. Four word comparisons screen a 32-slot group. Every candidate must pass occupancy and the entire remaining tag comparison, including candidates with a zero tag. This preserves exact membership. The byte is taken from the stored tag, so the extra cost is per-stripe array overhead and last-group padding.

Two primary choices balance available space, with six further choices on pressure. Each spill is exact. In the general layout under the stripe lock, each group uses the high six bits of its existing 32-bit word for the occupied prefix length and the remaining 26 for the number of physical fallback residents with that first group as home. Even the largest supported stripe has at most 2²⁵ slots. Committing a new fallback adds one link. Replacing a resident removes its old link before installing a new one. A renewal preserves the count. Group expiration removes outgoing links and preserves incoming links from other groups. A generation reset clears all entries and links. A repaid resident can still be counted until physical reuse or removal. A zero count allows skipping fallback membership checks after primary misses. A placement search can still need all eight choices. Without a reclaimable candidate the request is denied. A caller receiving a positive delay must retry admission. Capacity can change during that interval. A batch reserves candidate slots during its locked prepare pass. Sibling claims are excluded. No debit is published for an aborted batch. Commit appends selected reservations densely in the reserved group, closing holes left by skipped alternatives. An unselected alternative can cause conservative refusal within a batch.

For full, ordered burst-one groups without grace, the oldest deadline selects the replacement candidate. The two primary heads compete on time. A renewal away from the head, an out-of-order fill or an incompatible policy disables this shortcut. Unordered groups can cache the minimum when no candidate is eligible. If that minimum becomes eligible, the group is scanned. Sibling reservations force a scan for placement. Reuse always checks the actual deadline. The 32-bit clock layout uses unsigned int storage for the common one-per-second case.

A cold insertion may bypass the general search only on the static burst-one wall clock after checking the cold-start floor, both primary groups, their capacity and clock ranges, the absence of earlier claims, disabled history, and the absence of secondary placements for this home. The slot is still reserved and only commit can write it.

The full-precision burst-one static clock can represent the exact readiness instant with a relative nanosecond delay. Other layouts retain fixed-point timestamps, packing the fractional part when the burst permits it. The compact timing option stores an upward-rounded anchor and a capped count of consecutive debits to preserve the initial burst. A continuing debit adds exactly one grid-aligned permit. It cannot accumulate another tick of error. A grant reset starts empty. Per-group translations preserve live deadlines. A rare global clock translation, a history epoch rotation, or a lease generation change can scan a stripe under its lock.

In storageStats, exactWrites and overflowWrites partition accepted debits by primary and secondary placement. deniedMisses counts capacity and reservation refusals, including tentative batch refusals. expiredReuses counts different-key replacements. isHot indicates residency. Keyed sketchEstimate contributes zero. A nonzero overflowWrites count does not imply any lost accuracy.

## Locality for large, long-interval ledgers

The large-table path applies to stripes with at least 16,384 slots, an exact static burst-one wall clock, compressed keys, no grace or history, and a permit interval of at least 2 × 2⁴⁰ ns. It activates only if the narrower relative time field saves at least one bit. Other policies retain the general layout. Allocation and lookup remain bounded per policy and process.

Each group has a contiguous 48-byte header containing four fingerprint words, a descriptor and an exact copy of the oldest deadline for ordered full groups. The descriptor uses 33 low bits for six routes, seven bits for occupancy and order, and a 24-bit base in units of 2⁴⁰ ns. The state is the prefix length plus the head. Sparse groups use head zero when ordered, full groups use the actual head and unordered groups use 64. Header alignment is JVM-dependent. A header can span two cache lines. A separate array pairs the rest of each tag with its full-precision relative deadline. At 105 million slots these fields take 38 and 47 bits respectively. A 32-slot group consumes 388 bytes before stripe and array rounding.

A grant floor must be repaid before the local path runs. During preparation a hit checks the resident's exact deadline. A full ordered group may use its synchronized oldest deadline. An out-of-order write disables that shortcut for the group until reset. Unordered groups and sibling claims may need a full scan. The last group can be partially filled. A draft holds an absolute deadline, so another committed reservation in the group can advance the origin without invalidating it. The same stripe lock covers publication and updates to all affected home counts. Replacing a spill with another on the same route leaves the count unchanged.

When the new deadline no longer fits, the writer advances the origin to the most recent grid boundary. It subtracts the change from each resident offset and clamps only already repaid entries. This never rounds a live deadline. It can change which repaid record wins a tie and thus future placement decisions. The worst common translation visits 32 slots. A rare global clock translation still scans a stripe. The local variant keeps repaid records until replacement or reset, so idle time alone need not reclaim every routing link.

Two primary addresses still span the stripe. Each leads to three more groups within its own region of 16 groups. A short terminal region joins its predecessor, giving a last region of 16 through 31 groups. Rotate the first primary by 1, 4 and 8 groups for choices 2, 4 and 6. Rotate the second by 2, 7 and 13 for choices 3, 5 and 7. Rotations wrap at the actual region width. The stored choice determines the inverse rotation and primary permutation. The resulting primary group and stored primary suffix determine the full address. Replacing a spill only needs the inverse rotation. The general layout retains reciprocal reconstruction.

A route counts physical residents from a particular primary group via one particular choice. Its only destination holds at most 32 slots. Three independent 11-bit fields store the pairs (2,3), (4,5) and (6,7), each as even + 33 × odd. A zero digit suppresses a membership probe. A full pair of primaries can still require all six placement checks. Reuse decrements the old route and increments the new one if applicable. Renewal preserves the route. The stripe lock covers all changes including reset. This layout requires a fresh ledger. When switching implementations, drain outstanding debt or preserve it through an independent migration mechanism.

## Experimental window API

Budget.checkWindowNanos(keys, times, delays, count) performs ordered, individually committed checkNanos calls. Supply stable arrays of at least count elements with a distinct output array. The call is synchronous. Other threads can interleave and a failure can leave a committed prefix. Use AdmissionBatch for atomic reservations. For eligible windows the implementation reads header hints 16 items ahead and payload hints six ahead. These reads do not authorize, reserve or update quota. The scalar path checks authoritative state under lock. Windows shorter than eight or unsupported configurations use a scalar loop. Prefer scalar checks for low latency. The experimental hints increased cost on the test host.

## Bounds

Packed.lean covers the per-byte comparison arithmetic, tag splitting, injectivity of the address suffix within a group, route counts, directory packing, reconstruction, the guarded lookup refinement, the ordered-head condition and checked reuse. It also proves the shadow-debt envelope, the exact burst-one clock threshold, an upper bound on clock error, and recovery under bounded new blockers. For a burst B, permit interval T, maximum rounding slack E and grace G, the previous generation of admissions stops occupying slots after B·T + E + G of uninterrupted refill without renewal. Round up to the next representable time. The bound assumes a fixed positive rate. New traffic can still occupy all candidate slots.

During a fixed no-refill burst of distinct, fresh, individually eligible keys, placement is a maximal matching in the fixed candidate graph after initial blockers are removed. It admits at least half as many keys as the best assignment in that graph and at most the number of available slots. This statement excludes transactional alternatives, repeated identities, policy refusals and changing availability. Packed.tla independently checks a bounded model including arbitrary retention hints. Routing.tla checks a finite physical directory with abort, retirement and replacement. Its negative controls clear a shared link prematurely, leak a count or change a count on abort. Locality.tla checks cached-head replacement and clock recoding against an independent remaining-debt clock. Its negative controls expose stale heads and premature repayment. Packed.lean proves exact reciprocal scaling, epoch and clock bounds, disjoint fields, FIFO rotation and conservation under the representation invariant. Regional.tla checks two individually counted routes and stale hints, with conservation counterexamples for three faulty variants. Packed.lean also verifies region inversion, radix arithmetic, visibility and ordered replay conditional on correct scalar steps. These checks do not verify JVM execution, distributed ownership or application-level fairness.

Run the core/API suites, lake build --wfail under formal/lean, and formal/check-tlc.sh with the pinned TLC jar. Use the exact shadow of actual admissions to check safety. Measure refill deadlines, returning customers, new-key refusals and sustained overload separately.

## Static single-owner partitions

OwnedAdmission is a standalone, process-local engine for a large, static burst-one policy. Use it only when the service can route each key to a designated thread and use a common monotonic clock. It has no dynamic grants, cross-policy batches, escrow, estimator, grace or history. Do not combine its decisions with a separate limiter authorizing the same budget. There is no attachment to a live RatebraidLimiter.

Construct the engine with an array of distinct owner Thread instances before starting them. The count must be a power of two through 64. The constructor requires at least 1,048,576 slots, a positive representable fixed-point rate, and a clock eligible for the regional path above. A rejected constructor supplies no working budget. For example, the following is a single-thread event loop binding.

```java
var policy = new LimitPolicy("daily", 1.0 / 86400, 1, 1);
var daily = new OwnedAdmission(policy, 105_000_000,
        OwnedAdmission.Layout.REGIONAL, Thread.currentThread());
long retryNanos = daily.checkNanos(keyHash, System.nanoTime());
```

For several threads, pass all owner threads to one constructor, safely publish the instance, and dispatch requests according to ownerIndex(keyHash). The low six mixed bits select one of 64 storage stripes. The low owner bits select a fixed subset of those stripes. Each check verifies the executing Thread by identity before touching state. A key is checked, committed if eligible and returned synchronously with no stripe lock. A rejected owner never advances the clock. Regressing timestamps are clamped at each stripe. Use trusted timestamps with successive gaps below half the signed-wrap cycle. The caller is responsible for ordering its stream.

There is no owner reassignment, crash recovery or state transfer. A missing owner can block its partition. Fail closed until the original owner returns or outstanding debt is safely migrated or fully drained. Allocating a fresh engine reissues quota. Treat a processing exception as fatal to the affected partition until state is reconciled.

### Optional cross-thread delivery

Create an AdmissionChannel per producer and destination owner. Each channel permits a single outstanding request. Only the configured producer may call offer and pollNanos. A false offer means the slot is busy and no new work was accepted. The designated owner calls serve from its event loop. A successful offer is pending until the producer polls a result. A poll returns -1 when there is no result, zero for a grant or positive nanoseconds for a refusal. Do not treat -1 as a grant. Discarding a response cannot refund a debit. Polling after a successful delivery returns -1 until another result arrives.

The volatile phase publishes input and response fields. Only the producer can change EMPTY to POSTED and DONE to EMPTY. Only the owner changes POSTED to DONE. Check completion even if a client disconnects. There is no cancellation or timeout refund. A bounded queue cannot guarantee service when the owner is descheduled. Prefer direct dispatch where an existing worker already owns the key.

### Aligned header

REGIONAL keeps the 48-byte heap header. ALIGNED allocates one direct buffer per stripe with up to 63 bytes of padding per allocation and takes a 64-byte aligned slice in native order. Each header occupies a single 64-byte block. It contains the 32 fingerprint bytes, descriptor, ordered head deadline, then a nibble per slot. The nibble contains the three choice bits and suffix bit eight. The remaining suffix starts at bit nine in the densely packed heap row. The deadline precision is identical. Equality checks the entire tag. Reading a victim choice no longer requires reading the row.

The extra 16 header bytes replace 32 times four payload bits per full group. Partial groups, padding and object overhead still cost space. Budget both direct memory and heap. Direct buffers are reclaimed by the JVM when unreachable and can outlive the policy. The layout assumes no particular physical cache size for correctness. The 64-byte stride targets common hardware and is an experimental performance option.

### Proof boundary

Packed.lean projects concurrent histories with fixed ownership onto individual keys, proves credit conservation for those histories and bounds delivered grants assuming each charged grant is accounted for. It checks lossless tag splitting and aligned field boundaries. Owner.tla explores direct and queued checks and deliberately broken ownership, reply and reset transitions. The proofs assume serialization, correct scalar steps and the stated publication rules. They do not establish JVM refinement, progress, transfer safety or distributed quota enforcement.

## Integrated dispatch and PRIMARY

This is an opt-in storage experiment for OwnedAdmission. All of its static policy
and sole-owner restrictions apply. Use the same instance on every owner, a
single trusted monotonic clock, and a consistent mapping for the entire life
of outstanding debt. Keep timestamps in a window smaller than 2^63 ns.
The engine provides exact comparisons of supplied 64-bit keys. Applications
remain responsible for mapping identities into that domain.

```java
// Construct once, before starting the owner threads.
var ledger = new OwnedAdmission(policy, 105_000_000,
        OwnedAdmission.Layout.PRIMARY, ownerThreads);
var inlet = new OwnerDispatch(ledger, selectorThread, 256);

// On the selector thread, a failed offer has no effect on the ledger.
boolean queued = inlet.offer(id, keyHash, arrivalNanos);
// On ownerThreads[i], as part of its existing event loop.
int processed = inlet.drain(i, 64, handler);

// For separate requests already on the correct worker, omit the queue.
long retry = ledger.dispatchNanos(keyHash, nowNanos, otherId, handler);
```

The handler implements execute(requestId, keyHash) and denied(requestId,
keyHash, retryNanos). The direct call returns a delay for a denial and calls
only execute on a grant. The queued path calls one of the two methods after
consuming the request. Only a committed grant can invoke execute. Never
execute on an offer result. If a handler throws, the entry has been consumed
and any debit remains in place. The drain propagates the exception. Drain
remaining work according to the application's shutdown and error policy.

Use one inlet per producer and drain them fairly. A lane has one writer for
each volatile cursor. The producer stores all fields before publishing tail.
The consumer reads the fields into locals before releasing head. A bounded
power-of-two distance allows signed wrap. Each lane reserves 24 bytes per
slot in primitive arrays, plus array and object overhead. A full lane returns
false immediately. Reject, defer or retry through the same authority.
There is no built-in scheduling, cancellation, durable delivery, live
repartitioning, deadline guarantee or execution pacing. A backlog can burst at
drain time because charging uses request time clamped at the owner's stripe
clock. Never accept client-supplied timestamps.

PRIMARY tests a single primary group. Each low-five-bit bucket has three
distinct nonzero shifts in the stripe. The two-bit choice selects the inverse
shift. Full equality uses the high suffix, side bit, fingerprint, choice,
group and stripe. In the aligned 64-byte header, bytes 0–31 hold fingerprints,
32–39 hold the first 16 two-bit counts plus state and base, 40–47 cache the
oldest deadline, 48–55 hold two-bit choices, and 56–63 hold suffix bit eight
and the other 16 counts. Byte ranges denote native-order words. The row
retains the original fixed-point deadline precision. Count min(3, n) over
physical spills, including repaid rows. A saturated removal recounts up to
three groups, excluding the outgoing row. Zero allows skipping secondary
membership checks. Placement can still require other groups, and retiring a
spill updates its source even for an otherwise local decision.

If all four groups lack a lawful slot, at most 128 primary residents and three
destinations each are considered. One eligible resident can move to an empty
or repaid destination, retaining its exact key and deadline. The old slot is
then reused for the incoming debit. No chained moves. With no safe destination
the request is refused. A failed search does not erase debt. On each side of
a move, row shifts preserve complete records within the group, so there are
no extra directory changes for those shifts. The full ring advances when
appending the newest debit. An older transferred deadline is inserted in
order. Both operations can shift up to 31 rows. No user callback or second
owner may observe an unfinished commit.

Packed.lean checks the abstract counter, inverse lookup, deadline, permutation,
ordering and dispatch credit lemmas. Primary.tla explores one projected
bucket with five identities, a capacity-one inbox and explicit stale rows.
It uses atomic owner transitions. Code-level coverage comes from the Java
directory reconstruction, sorted deadline, clock translation, queue wrap,
failure and replay tests. Neither model proves the JVM implementation.

## Fixed placement

The optional [FIXED owner layout](FIXED_PLACEMENT.md) trades the single
primary for two homes and an exact bounded reserve. The caller controls
whether to issue any speculative reads. The scalar path is recommended
for the measured workloads.
