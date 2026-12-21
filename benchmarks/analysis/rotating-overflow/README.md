# How many eligible requests return after overflow?

**Keep rotating overflow opt-in.** During the third overlapping peak it
recovered 95.37% of the requests admitted by an exact reference, up from
6.77% with the packed ledger. Repeating the original requests at their
individual refill deadlines recovered only 66.93%. A longer quiet period
allowed the filters to drain.

## Same-request fidelity

For each trace we intersected the requests admitted by the tested ledger
with those admitted by an independent exact ledger. We divided that
intersection by all exact grants. Percentages below are medians of five
per-seed ratios. The raw data also records total grants. For example, the
isolated ledger's final overlap grant count was 25.55% of the reference
while only 25.02% of the reference requests were admitted.

| Workload | Isolated | Packed | Packed with rotation |
|---|---:|---:|---:|
| Overlap, first peak | 28.44% | 71.59% | 99.87% |
| Overlap, second peak | 26.87% | 21.01% | 96.85% |
| Overlap, third peak | 25.02% | 6.77% | 95.37% |
| First trace repeated at +64 s | 25.46% | 36.26% | 66.93% |
| First trace repeated at +72 s | 27.59% | 67.35% | 72.43% |
| First trace repeated at +106 s | 28.37% | 71.62% | 99.87% |
| Sustained hot route, third peak | 25.73% | 9.98% | 62.38% |
| Balanced after idle, third peak | 79.62% | 94.62% | 100.00% |

During the third overlap peak, rotation served **26,529 of 26,530**
protected reference requests across all five seeds. Packed served 4,910
and isolated served 24,712. This 5% route is a measured cohort. The
implementation has no knowledge of its label and gives it no service
guarantee. The overall rotating result ranged from 95.30% to 95.43%.
Two seeds in the balanced final phase also fell just short of complete
fidelity despite the rounded median.

At +72 seconds the rotating arm still recorded a median of 33,205 legal
denials with free pages. Exact space alone cannot remove old membership
evidence. A request can remain blocked while a newer debit in its bank
is live. At +106 seconds all previous debits have drained and the
remaining loss occurs during the new peak. Under sustained load new
collisions can continue indefinitely.

## Cost and safety

Both packed arms used 81,920 shared slots, 16 slots per page, a 65,536
logical ceiling per policy, 2,048 private slots per policy and a 4 by
2,048 sketch. The reachable graphs measured 4,671,608 bytes for packed
and 4,650,104 for rotating. Isolated used 4,081,624 bytes with 12,288
exact slots per policy. Graphs exclude transient allocation and JVM
infrastructure. Very small configurations can incur extra filter overhead.

In the third overlap peak median all-call p99 rose from 2.02 to 2.30 µs
and p99.9 from 47.79 to 79.08 µs for packed versus rotating. At +72 s
p99 rose from 1.79 to 2.82 µs. Grant fractions differ sharply and the
host ran other jobs. These are diagnostic timings only. Maintenance at
phase boundaries is recorded separately.

An independent exact ledger advanced only on actual grants checked every
admission across all four constraints. **Zero observed unsafe grants**
in 32.4 million timed and 6.48 million graph attempts. Graph runs reuse
the first traffic seed. Five warmed timing JVMs per cell and one separate
graph JVM per cell produced [timing rows](time.csv) and [graph rows](graph.csv).
Warmup events are excluded. Local JDK 21, single admission thread, six
shapes running concurrently on separate logical CPUs. No dedicated-host
or production latency claim.

## Why rotation is conservative

In virtual time, every accepted single-burst key has recovered its
entire previous permit. Its new deadline is the current clock plus
one permit, including the fractional anchor. Exact slots remain
authoritative. On a failed segmented append, the owner adds three bits
to its current bank and records the last deadline. A cold lookup checks
both live banks, newest first, and uses the latest matching deadline.
The owner only clears a bank once its last deadline has passed. All
operations hold the owner lock. The first spill opens a window lasting
one permit interval. A later spill starts a new window once that
interval ends. A single cohort expires less than two permit intervals
after any member's insertion. This limits the lifetime of that cohort,
not the delay from independent false positives in later windows.

The [Lean model](../../../formal/pool/SharedMemory.lean) checks membership
preservation, safe rotation, clock translation, negative lookup and
the timing bounds. [TLC](../../../formal/pool/Rotation.tla) explores
1,755 states with colliding bit masks and checks conservation, deadline
order and full drain. Premature reuse and ignoring the previous bank
each violate conservation. These are abstract obligations. Java tests
separately exercise fractional deadlines, rebase, atomic rejection,
concurrent reuse, mixed burst sizes, empty start and randomized churn.

## Reproduce

Use the [build instructions](../../SHARED-POOL.md). Run each shape with
the listed CPU mapping on a machine with those CPUs available.

```sh
for pair in overlap:1 frontier:2 drained:3 sustained:4 balanced:5 lag:6; do
  shape=${pair%:*}
  python3 benchmarks/shared-pool-matrix.py candidate.jar footprint-agent.jar "results/$shape" \
    --cpu "${pair#*:}" --engines isolated,packed,rotating \
    --seeds 201,202,203,204,205 --shapes "$shape" &
done
wait
lean -DwarningAsError=true formal/pool/SharedMemory.lean
bash formal/pool/check.sh tla2tools.jar
```

Compute the median of `100 * oracleHits / oracle` within a shape, phase
and engine using time.csv. Protected totals sum `protectedHits` and
`protectedOracle` across the five timing seeds. The standard matrix
report also provides the older count ratios. Traffic seeds are fixed,
while placement and membership salts vary between JVMs.

All phases offer 120,000 requests over 12 seconds. Overlap changes hot
routes at 0, 30 and 60 seconds. Frontier, lag and drained repeat the
first trace for the third peak at 64, 72 and 106 seconds respectively,
after a second peak starting at 30 seconds. Sustained keeps the same
hot route with new identities on each peak. Balanced selects among
five routes with 82 seconds between starts. Every trace also exercises
the small sixth route, aggregate, device and tenant limits.
