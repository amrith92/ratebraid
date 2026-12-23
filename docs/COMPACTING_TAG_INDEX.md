# Compacting tag index

For static burst-one admission with a configured memory budget, try the compacting tag
index when a burst-one account ledger has too many outstanding debts
to retain full identities. The default is unchanged. Prefer exact keys
when they fit, or consider [quotient storage](QUOTIENT_STORAGE.md) when
identities must be recoverable. A tag collision can delay an eligible
request. This option is unsuitable if every eligible request must pass.

## Choosing storage for returning accounts

For static burst-one accounts, start with **shared exact placement** when
approval accuracy matters. In 1.1.0, the one-argument compacting
index selector uses this placement. The ordinary limiter builder still
requires an explicit opt-in to compacting storage.

```java
var limiter = RatebraidLimiter.builder()
        .withPolicies(List.of()).withMaxPolicies(3)
        .withShardCapacity(16_384).withSketch(4, 4_096)
        .withSegmentedExactMemory(8_192, 2_048, 16)
        .withCompactingTagIndex(16_384)
        .withStagedAdmission(1, 1_000).build();
```

Each account first uses a private exact slot. When its private sets
fill, the stripe can borrow pages from the 8,192-slot shared pool before
falling back to compacting tags and then rotating filters. Each policy
keeps its own 2,048-slot reserve. The tag arena has a separate 16,384
slots. The example uses the Admission Bench settings. Size the worker
and CPU arguments for your deployment.

| Selector | Placement for eligible accounts |
| --- | --- |
| `withCompactingTagIndex(slots)` or `withCompactingTagIndex(slots, false)` | Private exact slots, then shared exact pages, then tags |
| `withCompactingTagIndex(slots, true)` | Direct to tags after private exact slots for rates on the compact grid |
| `withRetryAwareTagIndex(slots, reserve)` | Direct where eligible, with an additional exact reserve for collisions |
| `withSharedRetryAwareTagIndex(slots)` | Shared exact placement and an optimized retry reserve funded by packing block IDs |

### Experimental shared placement with retry recovery

In a source build with this option, replace the storage call in the
example with `withSharedRetryAwareTagIndex(16_384)`. Keep segmented exact
memory and staged admission enabled. This combines shared exact pages
with a stripe-local retry reserve. Only an authorized grant can enter
the reserve. If it fills, the regular conservative fallback still applies.

The selector keeps all requested tag slots. It packs 16-lane block IDs
into 16 or 24 bits to fund the reserve. Use the standard directory size
and at most 16,777,215 blocks. The selector rejects `withSizedOverflow`.
For the [million-account replay](https://github.com/amrith92/ratebraid/tree/1454a17b36037ce94d0c09cda6b1f0b77fdf37af/benchmarks/shared-retry-pressure),
`withSharedRetryAwareTagIndex(1_156_720)` provides 64 reserve entries
per stripe. Inspect retained bytes on your own JVM. The sizing rule is a
layout estimate and does not bound the entire application heap.

At high occupancy most scanned blocks can still be entirely live. A
rounded-down earliest deadline in the existing bucket header lets the
limiter skip those scans. If deadlines are close or the bucket clock
has advanced through many epochs, the shortcut can be less useful.
Under severe undersizing, the reserve alone cannot ensure recovery.

Choose the backend before admitting traffic. Drain or preserve outstanding
debt before changing it. Avoid running both limiters as independent sources
of permits during a migration.

### Measured trade-offs

The [Admission Bench comparison](BENCHMARKS.md#shared-exact-placement)
matched all 40 million Twitter decisions with shared placement. Returning
accounts still lost a median 23,765 approvals per 100,000 synthetic offers.
The shared configuration outperformed the direct retry control on hot-tenant
throughput in this run. Tail results varied by workload. Measure scheduled
latency, missed approvals and repeat refusals together.

## Optional directory sizing and shorter expiry windows

Add `.withSizedOverflow(1)` to a staged compacting index to size the small
directory with a target of two 16-slot blocks per destination. Start at
the largest power of two no greater than slots / (32 × stripes), clipped
to [1, 32], then apply the large-arena growth rule below. With 64 stripes
and 16,384 slots this starts at eight buckets instead of 32. Fewer routes
reduce fragmentation but can increase tag aliases and compaction work.
On the direct path, initial cluster 006 median misses fell to 11, while
one placement introduced six misses on cluster 001.

The same option accepts 2, 4 or 8 for finer expiry. S slices use S + 1
rotating banks. Partition the old two-bank bit budget across them, rounding
down to whole words with a one-word minimum per bank. Include object and
array overhead in sizing. A bank accepts inserts for less than 1/S of a
refill period, and its latest expiry covers every member. An unrelated
positive match can still delay admission. Under synthetic churn the
four-slice direct option missed a median 2,807 approvals compared with
1,265 for sizing alone. Leave slicing off unless measured data supports
it. Existing configurations retain their original routing and expiry.

See the [verification scope](https://github.com/amrith92/ratebraid/tree/main/formal/compacting) and
[Admission Bench](https://github.com/amrith92/admission-bench) for the
benchmark contract. These cache traces use imposed budgets and timing.

## Configure once, before admission

This example uses shared placement with a larger tag arena.

```java
var limiter = RatebraidLimiter.builder()
        .withPolicies(List.of())
        .withSketch(4, 512)
        .withShardCapacity(16_384)
        .withSegmentedExactMemory(1_024, 1_024, 64)
        .withStagedAdmission(2, 1_200)
        .withCompactingTagIndex(1_143_920)
        .build();
var account = limiter.bind(new LimitPolicy("account", 1.0 / 64, 1, 60));
var service = limiter.bindPinned(new LimitPolicy("root", 10_000_000, 2_000_000, 60), 1);
var batch = limiter.newBatch();  // keep one per calling thread
batch.add(account, accountId);
batch.add(service, 1);
long retryNanos = batch.checkNanos(System.nanoTime());
```

Zero means the batch was admitted. A refusal spends no permits.
Use the same monotonic time domain for the entire limiter. This example
uses a static allocation with a single owner. Multiple replicas need
consistent ownership of each identity and conserved shares of the root.
A restart or a change of backend must respect outstanding debts. There
is no automatic conversion or recovery of a live ledger.

The setting selects spill storage across the limiter. It requires staged
admission, segmented exact storage and static fixed-point allocation.
It applies to ordinary keyed budgets whose allocated burst is one.
Pinned roots, larger bursts and explicit quotient bindings retain their
own storage. Choose one spill option. Calling another spill selector
such as `withIndexedOverflow` replaces the selection. Existing FIFO
callers keep their original limit and behaviour.

* With `direct=true`, eligible rates divisible by 3,906,250 nano-permits
  per second use their private exact reserve and then the tag index.
  Other rates and `direct=false` retain shared exact placement first.
* The example earns four deadline quanta per nanosecond. It accepts
  arbitrary nanosecond arrivals without clock rounding at that rate.
  Other rates can round debt upwards by less than 1/256 nano-permit.
  Aliases and conservative fallback can delay service further.

## Retry-aware exact reserve

Use this option when the same eligible accounts repeatedly lose to earlier
arrivals under the same tag. In the builder above, replace the final storage
call with `.withRetryAwareTagIndex(1_142_384, 64)`. Keep staged admission
and segmented exact memory enabled. Use one setting for the lifetime of the
ledger. Existing configurations keep their original memory layout.

The first argument counts positions in the **shared tag arena**. The second
counts **additional exact positions per eligible stripe per policy**. Supply
a power of two from 8 to 1,048,576. The builder uses direct placement where
the allocated rate permits it. Budget 24 payload bytes per exact slot plus
array and object headers. The builder does not subtract those bytes for you.
Here are the paired configurations for a single 64-stripe account policy
and a pinned service. Remeasure if the policy count, JVM or shard count changes.

| Live debts | Ordinary compacting slots | Retry-aware slots | Exact positions per stripe |
| --- | ---: | ---: | ---: |
| 1M | 1,156,720 | 1,142,384 | 64 |
| 10M | 11,813,824 | 11,713,472 | 512 |
| 100M | 114,237,664 | 113,449,184 | 4,096 |

A refusal alone tells us little. Six extra bits of the granting key's hash
distinguish some collisions from a retry of the same key. A mismatch marks a
group for future placement. It cannot admit a request. On a later authorised
grant, a free exact slot may hold the full key and its deadline. The previous
winner can then renew there, leaving the tag available to another account.
An unexpired owner cannot be displaced. A matching six-bit value, a full
set or pressure on the fallback can still cause repeat refusals.

These bits shorten the relative time field from 40 to 34 whole nano-permit
bits, retaining all eight fractional bits. The range falls from about 1,100 to
17.18 permits. A translation scans a stripe. Measure that cost at the intended
rate, especially on fast-refilling keys. Prefer exact storage when it fits.

In the [paired replay](https://github.com/amrith92/ratebraid/tree/main/benchmarks/retry-reserve), 71,988 of
73,194 initial misses recovered at 100M. Return refusals fell from 75,303
to 3,315. Decision p99 rose from 3.807 to 4.628 µs and p99.9 from 138 to
261 µs. These were supplied-time trials on a shared VM. The ordinary backend
figures below use separate traces.

## Budgeting

The first argument is a count of slots, a multiple of 16 from 16 through
536,870,912. The shared arena consumes eight payload bytes per slot.
Each eligible policy also needs a directory in each keyed stripe.
By default, for S slots, start with B = 32 buckets and double B while S exceeds
64 × 112 × B, up to B = 65,536. Directory payload is 36 × B bytes
per stripe per eligible policy. Add Java object and array headers,
private reserves, shared exact storage, observation counters, rotating
banks and transaction workspaces. The earlier direct-placement example measured 9,888,856
reachable bytes with one caller. Measure again after binding every
policy in your own application.

One bucket can reach at most eight blocks of sixteen entries. Fewer
stripes, skew, a small number of busy buckets, multiple policies and
partially occupied blocks reduce usable capacity. The slot count alone
does not determine how many identities can be admitted.

## Publication and reclamation

The staged protocol still locks the keyed stripes before the root,
rechecks at the joined timestamp when necessary and publishes the root
only if all mandatory probes succeed. The keyed locks protect pending
commits while the root becomes available to another transaction.

Compacting stripes without a retry reserve store a lower bound on the
earliest whole deadline in 21 spare bucket header bits. Strictly before
that bound, every lane is live and the stripe can skip the scan. At the
boundary it checks fractional deadlines. Changing the clock origin clears
the bound. Local retry stripes also need a clock offset. The experimental
shared retry selector fits that offset and the bound in the same header.
It uses one sticky flag to decide whether a reserve probe may be needed.
Every probe still checks the key or hint group before using the reserve.

An in-place renewal retains the later deadline. If another entry in the
same batch has already claimed the same tag, commit rechecks it under
the lock. Every occupied lane is tested before retiring an entire head
block. Under block pressure the stripe packs live entries towards the
front, clears the unused tail and returns whole empty blocks. When the
pool is empty it can inspect up to sixteen other buckets in the same
stripe. A failed placement uses the existing rotating fallback. The
arena monitor protects block transfer. A long-idle origin shift may
translate the whole stripe under its lock.

## Measurements

### Individual nanosecond arrivals, full live population

Each position was offered at 137 + 500i ns, then again at intervals
of 64 seconds. A separate fresh account was tried after each refusal
until that position had an outstanding debt. These attempts are excluded
from the scored population. Each wave ended with exactly N live debts.
The cap at each size was the smaller of the two earlier measured
quotient footprints.

| Debts targeted | Wave | Bytes | Scored grants | Served % | p99 µs | p99.9 µs |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 1M | Initial | 9,888,856 | 999,533 | 99.953300 | 1.402 | 28.514 |
| 1M | Refill | 9,888,856 | 1,000,000 | 100.000000 | 1.643 | 34.685 |
| 1M | Replace | 9,888,856 | 998,825 | 99.882500 | 16.130 | 69.500 |
| 10M | Initial | 99,881,048 | 9,994,154 | 99.941540 | 1.823 | 36.479 |
| 10M | Refill | 99,881,048 | 9,999,999 | 99.999990 | 2.054 | 48.962 |
| 10M | Replace | 99,881,048 | 9,988,436 | 99.884360 | 5.119 | 71.945 |
| 100M | Initial | 962,125,400 | 99,927,136 | 99.927136 | 2.976 | 101.000 |
| 100M | Refill | 962,125,400 | 99,997,772 | 99.997772 | 2.986 | 66.244 |
| 100M | Replace | 962,125,400 | 99,854,634 | 99.854634 | 8.295 | 183.000 |

At 100M the first wave required 72,935 additional attempts.
All 100 million winners were tested at the exact refill boundary.
2,228 were refused then. Replacing every account
required 145,604 extra attempts to restore the full population.
The graph stayed within the 962,125,416-byte ceiling. The three loops
took 289.9, 248.4 and 360.6
wall-clock seconds. Maintaining 100M outstanding grants on this policy
in real time would require 1,562,500 successful admissions per second.

### Original every-four-millisecond groups

This trace retains the previous tag index's slot counts and memory
ceiling. It replays all original offers at refill, including previously
refused names. The last wave changes every identity. Additional offers
to reach N live debts occur only after scoring that last wave.

| Debts targeted | Wave | Bytes | Scored grants | Served % | p99 µs | p99.9 µs |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 1M | Initial | 9,991,256 | 999,543 | 99.954300 | 1.674 | 154.000 |
| 1M | Refill | 9,991,256 | 999,543 | 99.954300 | 2.154 | 262.000 |
| 1M | Replace | 9,991,256 | 999,107 | 99.910700 | 12.283 | 505.000 |
| 10M | Initial | 99,991,256 | 9,994,169 | 99.941690 | 2.064 | 169.000 |
| 10M | Refill | 99,991,256 | 9,994,168 | 99.941680 | 2.134 | 147.000 |
| 10M | Replace | 99,991,256 | 9,988,384 | 99.883840 | 5.851 | 167.000 |
| 100M | Initial | 962,242,520 | 99,926,994 | 99.926994 | 4.087 | 295.000 |
| 100M | Refill | 962,242,520 | 99,925,121 | 99.925121 | 4.429 | 156.000 |
| 100M | Replace | 962,242,520 | 99,855,278 | 99.855278 | 10.310 | 119.000 |

The 100M grouped run renewed 99,925,121 of 99,926,994
previous winners. Across the two series no forbidden grant was seen
in 22,537,695 sampled early, duplicate and still-live probes.
These samples complement the model checks and Java tests.

All figures are from synthetic, single-caller replays with supplied
timestamps on a shared VM. One run per size and schedule. The two
series overlapped. The measured graph excludes the external oracle,
measurement buffers, VM overhead and transient allocations. It is
not an RSS ceiling. Percentiles include all scored decisions and exclude
guard requests and extra offers. Wall times include driver overhead.
The schedules do not demonstrate a sustained wall-clock arrival rate,
production tail latency, or a universal bound on false denials.

See the [driver and measurement protocol](https://github.com/amrith92/ratebraid/tree/main/benchmarks/compacting-tags),
[recorded measurements](https://github.com/amrith92/ratebraid/blob/main/benchmarks/compacting-tags/summary.csv)
and [verification scope](https://github.com/amrith92/ratebraid/tree/main/formal/compacting).

## Optimized reserve

This section describes direct placement. For the combined option, see
[shared placement with retry recovery](#experimental-shared-placement-with-retry-recovery).

For a static, burst-one account budget with staged admission, replace
`.withRetryAwareTagIndex(1_142_384, 64)` with
`.withOptimizedRetryAwareTagIndex(1_142_384, 64)` for the same allocation.
The default and the previous opt-in remain available. Choose the backend at
construction. Changing a running limiter by discarding its state loses live debts.

For one eligible policy with 64 stripes, the single-argument overload takes
the original compacting slot budget. It chooses a power of two of at least
eight owners per stripe, at least one per 32,768 input slots, and subtracts
three main positions per owner across all stripes plus 2,048 for overhead.
Both the input and the remaining arena must contain whole blocks of 16.
Measure the resulting graph for your configuration. This is not a JVM heap cap.

Eight sticky bits in each bucket header let most requests skip the exact set
until a possible collision has been seen. The other thirteen spare bits
select a local clock offset. A routine clock slide visits at most 128 lanes.
A full translation is still possible, and the filter can saturate over time.

On a tag hit the stored deadline selects six bits of the hash to compare.
The bits change across renewals. A mismatch still refuses the request.
The hint for a later grant is protected through one refill using the unused
key word of an unowned slot. This can preserve a chance for an earlier
pair when another group maps to the same eight positions. A full set can
still lose hints and change which accounts are served. Every grant requires
all budgets to pass, with exact ownership rechecked at commit.

See the [paired tests and trace replay](https://github.com/amrith92/ratebraid/tree/main/benchmarks/optimized-reserve)
and [verification scope](https://github.com/amrith92/ratebraid/tree/main/formal/compacting).
