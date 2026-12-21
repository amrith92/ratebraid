# Shared admission with segmented account storage

Keep the existing shared admission path as the default. Segmented storage
earns its keep when the hot policy changes after previous debts expire.
When two peaks overlap, the smaller shared pool loses half the grants
available from isolated tables at approximately the same footprint.

This branch ports the storage code from #39 at 4a432a2 onto the execution
code in #36 at a64b142. The three exact-tier and arena classes are unchanged.
The limiter still ranks locks, advances clocks, prepares every target and
commits only a successful selection. PermitLedger keeps the three-word
cell layout. Exact hits update observations. Only a spill updates the
overflow deadline. Fractional parts use the logical cell index.
The timing variants under ../combining remain benchmark-only.

## Opting in

```java
var limiter = RatebraidLimiter.builder()
    .withPolicies(List.of())
    .withSketch(4, 2048)
    .withShardCapacity(65536)
    .withSegmentedExactMemory(45056, 1024, 16)
    .build();
```

The arguments are total borrowed slots, private slots per keyed policy,
and slots per page. Capacity limits each policy's logical shared address
space. Private slots are never lent. A packed stripe grows one page at
a time and moves the last entry over a recovered one during compaction.
An exhausted pool, a full stripe or a full 32-entry chain sends the
incoming debit to policy-local conservative overflow. Collisions can
suppress a legitimate request. Physical ownership and quota isolation
do not guarantee a minimum grant fraction.

The optional synchronous route path adds `withIncrementalPairEscrow(4)`
before build. Both paths use static fixed-point accounting. Leases and
other escrow controllers are excluded from the pooled configuration.
Escrow always samples the limiter clock, including maintenance. Otherwise
pass the same monotonic time used for admission to
`reclaimSharedExactMemory(nowNanos, checks)`. Each check visits one
registration position, skips busy owners and inspects at most a page of
records plus possible clock rebase work. A separate maintenance executor
can clear idle owners. The integral pair shortcut also checks active
stripes every 64 pressure visits. No background thread starts on build.

## Local paired replay

Each cell gives grants as a percentage of exact-reference grants. Sizes
are reachable object graphs in MiB. The final column is the median all-call
p99 in the overlap phase. See [raw rows](local.csv) for protected traffic,
grant tails, maintenance cost and occupancy. Each phase has 32,000 offers
and 30,400 exact grants per fork.

| Configuration | MiB | Balanced | 95% to one policy | Overlap | Overlap p99 (ns) |
|---|---:|---:|---:|---:|---:|
| Mirrored | 2.744 | 53.13% | 18.78% | 17.78% | 489 |
| Mirrored, wider sketch | 2.088 | 81.83% | 33.02% | 32.77% | 447 |
| Isolated exact | 1.984 | 100% | 67.00% | 67.15% | 594.5 |
| Sparse shared | 2.069 | 79.33% | 66.79% | 22.02% | 507 |
| Segmented | 2.233 | 100% | 100% | 71.28% | 637 |
| Segmented, smaller arena | 1.972 | 100% | 100% | 33.06% | 703 |
| Mirrored with escrow | 2.749 | 53.18% | 18.86% | 17.91% | 490.5 |
| Segmented with escrow | 2.237 | 100% | 100% | 71.33% | 621.5 |

The equal-slot comparison gives each configuration 49,152 physical cache
or exact slots across four policies. Shared layouts reserve 1,024 each
and pool 45,056. The smaller arena pools 32,768. The wider mirrored
control trades most cache slots for twice the sketch width. In balanced
traffic the sparse pool mapped 45,056 slots for a median 6,033 live
shared debts. Segments mapped 28,216 for 26,304. During overlap the full
segmented pool held a median 44,519.5 live entries across 45,056 slots.
Compaction cannot recover capacity tied up in live debt.

The larger segmented pool used 12.6% more reachable memory than isolated
tables. The nearly equal-byte comparison reversed the result during
overlap. Even the larger pool had a median 9,194.5 legal denials against
its own grant history in that phase. Repeated requests after false
denials explain why this count can exceed the gap to the ideal total.
The protected policy retained 99.94% of its ideal overlap grants in the
median full segmented run. This is a workload observation only.

The host was shared. The test uses a single driver, four logical workers,
and virtual time. It measures in-process service time including batch
assembly. It cannot establish concurrent throughput, socket effects or
end-to-end arrival latency. The grant mix differs across arms. Overlap
grant p99 was 679.5 ns for segmented and 630 ns for isolated. Segmented
escrow reached 12.13 µs all-call p99.9 under skew. The 20,480-position
maintenance pass before skew took a median 1.53 ms for segmented storage,
outside the timed calls. Size is a separate instrumentation pass over the
limiter, excluding batches, workload state, static fields, reference
referents and VM roots. It measures neither peak nor exclusive retained heap.

## Reproduction

```bash
./gradlew :benchmarks:jmhJar
bash benchmarks/convergence/run.sh benchmarks/build/libs/*-jmh.jar > /tmp/pairs.csv
python3 benchmarks/convergence/summary.py /tmp/pairs.csv
```

OpenJDK 21.0.13.1 on Linux, 256 MiB fixed heap and Serial GC. Eight
fresh-JVM timing blocks rotate arm order. Each fork warms four times,
then measures a new limiter. A ninth block measures memory only. Seeds
match across arms within a block. The limiter draws independent salts.
The test checked 6,144,000 measured offers and another 768,000 in the
memory runs. Every actual grant was checked against its own exact route
balance and account history. The run aborts on an unsafe grant. A separate
ideal history grants each fresh identity and rejects the immediate repeats.
There were no observed unsafe grants.

The route allows 100k/s with a 10k burst for a 50k/s trace. Each account
has one permit and an eight-second recovery period. Each twentieth offer
repeats the previous pair. The balanced phase starts at 1 s, the skewed
phase at 11 s and the rotation at 13 s. Five percent of fresh IDs in
the latter phases go to a protected fourth policy. The others switch
from the first to the second policy while earlier debt is still live.
The route is deliberately well funded. The tests in SegmentedPairTest
exercise donor fallback, competing writers and route exhaustion separately.

See [safety checks](../../formal/pool/README.md). Keep the integration
experimental pending a concurrent, dedicated comparison with overlapping
bursts and the same byte budget, including scheduled-arrival tails.
