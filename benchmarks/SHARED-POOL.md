# Shared bounded exact memory (experimental)

This opt-in is stacked on the lifecycle-aware fixed-point ledger:

```java
var limiter = RatebraidLimiter.builder()
    .withPolicies(List.of())
    .withSketch(4, 2048)
    .withShardCapacity(65_536) // virtual shared address space per keyed policy
    .withSharedExactMemory(81_920, 2_048, 16) // total arena slots, reserve/policy, page size
    .build();
```

A physical arena is preallocated once. Each stripe gets a nonborrowable
private tier and a bounded directory of *logical* shared pages. One
candidate set is in its private reserve and the other is in its virtual
shared address space. On a committed insertion, an unmapped page can
borrow if the arena has space. Otherwise the ordinary conservative
overflow path preserves debt. An exact hit does not enter the arena
monitor. The free list uses a short monitor only for page borrow and
release; no path acquires a policy lock while holding that monitor.
There is no wait-free latency claim.

Each policy retains its own sketch, counters, epochs, salt and quota.
The pool always supports fractional residues; private reserves only
allocate them for fractional rates. The current mode is static
fixed-point only, and rejects leased quotas and escrow. The reserve
must be a positive multiple of four slots times the stripe count.
Actual effective exact occupancy depends on placement and collisions.
The default page size is 64; smaller powers of two down to four allow
a fragmentation/synchronization trade-off.

For idle stripes, call periodically from a maintenance executor:

```java
int released = limiter.reclaimSharedExactMemory(System.nanoTime(), 1024);
```

Use **the same monotonic time domain** as the admission calls; replay
drivers pass virtual time, never wall-clock time. This visits at most
the supplied number of registry positions and skips contended owners;
each successful lock checks one logical page, plus the existing
clock-advance/rebase cost. Active stripes opportunistically check a
page every 64 clock advances while the pool is exhausted. Only
completely recovered pages are reissued. A scheduler can sweep fewer
positions more often; no background thread is created by the limiter.
Arena capacity never shrinks to the GC. Maintenance and rebase time
must be included in production latency and resource budgets.

The payload bound is 20 times total shared slots (8-byte key, 8-byte
deadline, 4-byte fraction), plus 4 bytes per physical page in the free
list, private payload of 16 or 20 bytes per slot, the bounded directory
(4 bytes per logical page per stripe), and policy-local sketch arrays.
Include object/array headers, owner registry, locks and metadata in
actual graphs. The static max-policy count bounds all per-policy
allocations. This does not bound other application or JVM memory.
No live debt crosses policy namespaces, but borrowers can exhaust the
surplus and induce conservative denials. Isolation is storage
ownership and quota safety, not guaranteed goodput.

## Incrementally resized segments

[Dedicated results and raw measurements](analysis/segmented-dedicated/)
compare the original layouts, packed variants and exact alternatives.
[Shared-host checks](analysis/segmented-local/) also isolate the effect
of maintenance cadence during overlapping peaks.

Use `withSegmentedExactMemory(81_920, 2_048, 16)` in place of
`withSharedExactMemory` above for the packed variant. The arena stays
fixed. Each stripe grows or shrinks its borrowed portion by one page
at a time. There are two private candidate sets and a fixed bucket
index over the dense shared prefix. A stripe can address at most 65,535
shared positions. Links use two bytes per arena slot. Each stripe has
one two-byte head per bucket, with the bucket count rounded down to a
power of two from capacity per stripe divided by eight, minimum one.

On expiry a stripe fills the gap with its last record and repairs both
chains under its own lock. Prepared hits are resolved again at commit.
A sweep examines up to one page worth of records and returns at most
one page. A failed or capacity-limited append can check four positions
for expiry. If a chain already has 32 entries, the stripe is full, or
no page is available, the incoming deadline goes to local overflow.
There is no rehash of the entire ledger on resize. Clock rebase still
walks the owner's mapped pages.

After compaction each nonempty stripe has fewer than one page of
unused positions. Unswept expired records, live records from a previous
traffic peak, private reserves and per-stripe limits still affect
admission. The diagnostic scan `liveSharedExactSlots()` uses each
stripe's last observed clock. Use it outside timed admission with a
quiescent limiter. Together with free page counts it measures occupied
shared slots directly.

## Benchmark

`SharedPoolReplay` uses eight keyed policies and a scalar root. Each
request enforces four independent constraints atomically: root, a
route-specific long-recovery identity, a device and a tenant. Six
routes have the same independent quota; a low-volume sixth route
is measured as a protected cohort, not privileged to borrow. Three
12-second phases at 10k offers/s are separated by 70 seconds with
no admissions. Skew rotates the busy route; balanced distributes
requests across five routes. Explicit maintenance uses the replay
clock at phase boundaries. Two disjoint exact oracles respectively
audit actual grants and independently admit all offers, avoiding
attributing false denials to true capacity violations.

The fixed hybrid uses 12,288 exact slots per policy, the pool uses
81,920 global shared slots and 2,048 private slots per policy
(98,304 total exact slots). Page directories and the pool's residue
array mean **equal slot counts are not identical memory footprints**.
The half-arena configuration uses half the borrowed slots. All
hybrids keep width 2,048 per policy and four sketch rows. Bucket4j
with Caffeine recovery-based expiry and a test-and-commit wrapper
represents a practical Java composition; a dynamic primitive
scan/shrink ledger is a research baseline.

```sh
./gradlew :benchmarks:jmhJar
python3 benchmarks/shared-pool-matrix.py path/to/jmh.jar path/to/agent.jar results --seeds 82,83,84,85,86
```

The graph agent is `ArchetypeFootprintAgent`; build a premain JAR
as described in ARCHETYPES.md. Each timing fork warms with an entire
new workload, then constructs another gate. Graph and timing are
separate JVMs. All timing includes admitted and denied calls.
The new density metric is **live keyed obligations per MiB**:
outstanding debts in the independently audited actual-grant history
divided by reachable gate graph bytes in the same graph fork. It
does not claim every obligation is represented exactly, and must be
read alongside aggregate and protected-cohort utility. Lower
utility makes a raw latency ranking misleading. Maintenance time is
reported separately. These virtual-time single-owner results are
not dedicated hardware or end-to-end HTTP latency.

### Segmented replay

Pass `--engines shared,shared-16,shared-4,isolated,packed,wide,matched,compact,bucket4j,exact`
and `--shapes skew,balanced,nominal-skew,nominal-balanced,overlap`.
The packed arm uses 16-slot pages and the original 65,536 policy
ceiling. Wide doubles only that ceiling and its associated index,
directory and maintenance budget. Matched uses 61,440 shared slots
and 16-slot pages to approximate the 64-slot sparse graph size.
Compact uses 60,288 shared slots and 64-slot pages to approximate
the isolated graph size. Verify measured bytes on each runtime.
Nominal phases contain 24,000 offers. Overlap rotates the hot route
every 30 seconds with only 18 seconds idle and retains earlier debts.
Maintenance runs at the start of each phase. Occupancy is measured
after each phase, outside the timed path.

## Experimental recovery after overflow saturation

For segmented storage, add `withRotatingOverflow()` to try two policy-local
Bloom filters per stripe on keyed budgets with exactly one allocated burst
permit. Larger bursts retain the existing deadline sketch. No setting
changes by default. Retain the same sketch dimensions for observations.

The [recovery experiment](analysis/rotating-overflow/README.md) reports
same-request fidelity under rotation, at refill boundaries, after idle
time and during sustained pressure. Review the grouped expiry penalty
and tail timings before enabling this mode. Never replace a live ledger
with an empty filter while debt remains outstanding.

### Per-tag expiry before rotating fallback

For the eight-policy replay, the following experimental configuration
reallocates memory from observation epochs and page directories to 38,000
independent deadlines. Both packed configurations have 81,920 shared
exact slots and 2,048 private slots per policy.

```java
var limiter = RatebraidLimiter.builder().withPolicies(List.of())
        .withSketch(4, 2048).withShardCapacity(65536)
        .withSegmentedExactMemory(81920, 2048, 64)
        .withFineGrainedOverflow(38000).build();
```

The scalar FIFO uses 32 buckets per stripe and at most 64 records per
bucket. A 32-bit metadata load brings in the fingerprint and next link.
A slot uses a 16-bit tag, 16-bit link and the complete 96-bit virtual
deadline including its fractional part. Tags can collide. Matching tags
retain the later deadline. Empty chains and misses cannot clear the
rotating filter. Full chains and failed allocations use that filter.
Every cold check takes the maximum of all applicable deadline bounds.
No live slot is evicted to fit another key. A synchronized free list
transfers only detached, recovered slots across owners. This can add
contention when many writers spill. The holding stripe owns each lookup
and deadline update. One chain is swept per explicit maintenance visit
and once per 64 automatic checks. A clock rebase translates owned slots.

This mode clears the stripe's observation counters on window change
instead of storing an epoch per cell. It preserves observation width
and depth. The first access in a new window pays for clearing the rows.
The byte budget depends on the number of bound policies, JVM object
layout and page size. A small policy set may not save enough memory
to pay for the chosen arena. The arena is fixed at construction.

Use `frontier` for a repeat at exact expiry and `frontier-heavy` for
25% more requests per peak. Compare `rotating`, `rotating-64`, `fine-16`
and `fine` with the same seeds. Score `oracleHits / oracle` in phase 2
and report all-call tails alongside grant and denial tails. A zero
percentile for an empty outcome group is a missing value.

The [original unordered comparison](analysis/fine-expiry/)
show the recovery gain at the 64-second boundary, the higher admission
p99, and the drop in fidelity when the spill arena fills.

### Reading multiple fingerprints per load

Use `withGroupedOverflow(41400)` in place of `withFineGrainedOverflow(38000)`
for the grouped replay. The slot count must be divisible by three.
Each circular FIFO contains at most 21 nodes. A single long contains
a link in bits 0–15 and three nonzero fingerprints in bits 16–31,
32–47 and 48–63. Zero means unused and hash tag zero maps to one.
Deadlines and fractional residues remain full precision in separate arrays.
A miss avoids payload reads during the search. Each next node can still
require a dependent load. Individual requests see their own deadline
even when other lanes keep an expired record physically resident.

The existing probe retains the prepared fingerprint in the word otherwise
used for a nonsegmented version. It never retains a mutable physical slot
for the overflow write. After every constraint passes, commit rechecks
exact placement and appends at the current tail if needed. Reusing a
fully expired head rotates it directly to the tail. A maintenance visit
detaches one expired prefix for a single synchronized free-list transfer.
This avoids the second overflow walk. It leaves the separate exact-tier
recheck in place because compaction can move a prepared record.

See the [ordered comparison](analysis/ordered-expiry/) for reproduction
and measured limitations. Use `prior-fine` with the pinned #42 JAR to
compare against the previous unordered implementation. Here `fine`
denotes scalar FIFO, `equal-grouped` uses 37,998 lanes, and `grouped`
uses the savings for 41,400 lanes.

### Direct block lookup

The opt-in `withBlockOverflow(42912)` replaces the grouped call in
the eight-policy replay. Choose a positive multiple of 16 up to 65,520
slots. Each stripe has eight FIFO directories with eight block IDs each.
A block holds 16 tags in four consecutive longs. A lookup reads up to
eight IDs and 32 metadata words. No tag word supplies the next address.
Blocks can be scattered and Java arrays need not be cache-line aligned.
On a match the newest matching lane supplies the full-precision deadline.

Every lane expires independently. A block can be reissued only when
its last occupied lane has expired. Appends can recycle a recovered
head, and a sweep transfers a whole eligible prefix under one arena
monitor. On exhaustion the conservative fallback can delay recovery.
The larger directory and partially filled tails make policy count and
traffic skew important. Check reachable bytes for your configuration.

See [the block study](analysis/block-expiry/) for the measured budget,
recovery limitations and shared-VM latency controls.

### Repeated concentrated renewals

The following experimental configuration targets static one-permit
routes with a 64-second interval and a two-worker, 1.2-CPU budget.

```java
var limiter = RatebraidLimiter.builder()
        .withPolicies(List.of())
        .withSketch(4, 2048)
        .withShardCapacity(81920)
        .withSegmentedExactMemory(73728, 2048, 64)
        .withCompactOverflow(94208)
        .withStagedAdmission(2, 1200)
        .build();
```

The logical ceiling allows one hot policy to borrow the full shared
pool. Compared with the original 81,920 physical slots, this trades
8,192 exact positions for more compact deadlines. Each compact word
stores a 16-bit tag and a 48-bit relative deadline, including eight
fractional bits. The stripe slides its origin before overflow. Only
occupied lanes are examined. Each directory addresses eight blocks
of 32 records per bucket. A full bucket, exhausted pool or any deadline
outside the exact grid falls back to the rotating bank. This preserves
safety but can increase denials, especially for rates that are not
multiples of 1/256 permit per second after allocation. Check the
actual bound graph for your policy count.

Staging and compact storage are independent opt-ins. Staging requires
segmented storage without escrow. One mandatory pinned root is charged
only after all keys are ready. Alternatives and multiple pinned targets
take the ordinary all-lock path with the same keyed-first lock order.
A caller holding up a keyed write can still delay overlapping requests.

For a scheduled worker, use `batch.awaitArrival(dueNanos)` before
checking the batch. It waits outside the locks and returns false on
interruption without clearing the batch. Pass an absolute System.nanoTime
deadline. With fewer supplied millicores than 1,000 per worker the
worker parks between offers and uses blocking composite locks. The
budget is supplied at construction. The limiter neither configures
nor monitors the cgroup. Skip the wait for ordinary on-demand calls.
See [the shared-VM study](analysis/staged-admission/) for the trade-offs.

### Indexed expiry for concentrated churn

The [indexed study](analysis/indexed-expiry/) trades most shared exact
pages for fine expiry records. Use this opt-in profile only when the
load is predominantly single-permit. Recheck all bound policies,
especially overlapping budgets with larger bursts.

```java
var limiter = RatebraidLimiter.builder()
        .withPolicies(List.of())
        .withSketch(4, 2048)
        .withShardCapacity(16384)
        .withSegmentedExactMemory(1024, 2048, 64)
        .withIndexedOverflow(292864, true)
        .withStagedAdmission(2, 1200)
        .build();
```

The boolean selects direct spill for static single-permit routes whose
allocated rates are multiples of 1/256 permit per second. Each keeps
its private exact reserve. A full private set sends the debit straight
to the indexed arena. Pass false to let these routes borrow shared exact
pages too. Other rates still try the shared exact pool. The indexed
arena rounds their deadlines up by less than 1/256 nano-permit. At a
positive allocated rate of R nano-permits per second this adds at most
ceil(3,906,249 / R) nanoseconds to an isolated stored deadline. Collisions
or fallback to rotating banks can delay a grant longer.

Keep enough exact pages for larger bursts, which cannot use the indexed
arena. The two memory settings are independent. Simply enabling the new
directory with an unchanged slot count can increase retained memory.
