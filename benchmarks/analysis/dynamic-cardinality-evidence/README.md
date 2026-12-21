# Evidence: cardinality changes, expiry, and reclamation

**Verdict:** variable debt-bearing cardinality strengthens the case for a
bounded-state admission abstraction, but does **not** establish a universal
memory, utility or latency advantage for its approximate representation.
A deadline-aware exact ledger is a viable specialized alternative; a
provisioned fixed exact table is the strongest measured competitor.

## Coverage and safety

| Runs | Forks | Offers | Observed unsafe grants |
| --- | ---: | ---: | ---: |
| Single-owner timing; 9 configurations × 2 horizons × 3 seeds | 54 | 45,360,000 | 0 |
| Separate phase-footprint forks; 9 × 2 × 1 | 18 | 15,120,000 | 0 |
| Four-worker, 100ms timestamp-wave concurrency; 5 × 3 | 15 | 12,600,000 | 0 |
| Combined | 87 | 73,080,000 | 0 |

All unbounded exact single-owner runs, including the deadline FIFO and
Bucket4j/Caffeine, match the independent reference's aggregate and
measurement-cohort grant counts, with zero same-history legal denials.
The concurrent audit verifies capacity on every actual grant, not
linearizability of rejected transactions. Focused lifecycle contracts and
the original atomicity/concurrent/restart checks also pass. Neither an
empirical audit nor the baseline's narrow invariant proof is a proof of
the entire production JVM implementation.

Evidence: [timing.csv](timing.csv), [footprint.csv](footprint.csv),
[concurrent.csv](concurrent.csv), [contracts.txt](contracts.txt),
[provenance.txt](provenance.txt). Method and reproduction:
[Dynamic cardinality](../../DYNAMIC-CARDINALITY.md).

## Long recovery: actual debt moves by more than two orders of magnitude

The 64-second reference has a median 1,662 outstanding keyed debts after
baseline, 420,282 after pressure-1, 430,230 after drain-early,
and 21,286 after drain-late. These count both keyed scopes, not distinct
users. The peak-to-initial ratio at the first pressure checkpoint is
approximately 253x. There are two growth and contraction cycles and a
returning-identity phase; only the workload clock changes, not limiter
configuration.

The following utility ratios are medians of the three timing forks.
Reachable MiB are separate instrumentation snapshots from seed 82.
Late cohort is the second-half measurement-only cohort, not an identity
class exposed to the limiter. Exact reference is 200,999 admissions per
pressure phase. The percentages are ratios of counts, not the fraction
of reference-identical request decisions.

| Configuration | Pressure-1 reachable MiB | Drain-late reachable MiB | Pressure-1 grants / reference | Pressure-1 late cohort / reference | Pressure-2 grants / reference | Drain-late grants / reference |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Exact scan/grow | 16.001 | 16.001 | 100% | 100% | 100% | 100% |
| Exact scan/shrink | 16.001 | 16.001 | 100% | 100% | 100% | 100% |
| Exact deadline FIFO, dynamic | 20.001 | 2.001 | 100% | 100% | 100% | 100% |
| Exact fixed, 131,072 slots/scope | 4.001 | 4.001 | 41.10% | 0% | 43.34% | 69.59% |
| Exact fixed, 524,288 slots/scope | 16.001 | 16.001 | 100% | 100% | 100% | 100% |
| Exact FIFO fixed, 131,072 slots/scope | 6.001 | 6.001 | 41.10% | 0% | 42.67% | 89.85% |
| Ratebraid, width 16,384 | 3.925 | 3.925 | 12.15% | 0.92% | 14.43% | 64.40% |
| Ratebraid, width 65,536 | 14.425 | 14.425 | 55.52% | 22.20% | 57.73% | 58.06% |
| Bucket4j + Caffeine | 167.535 | 12.286 | 100% | 100% | 100% | 100% |

At approximately a 5 MiB *reachable-state envelope*, the narrow
Ratebraid and fixed exact control both fit. Fixed exact serves more
overall but exhausts new-identity space and preserves no late cohort
during pressure; Ratebraid serves a small nonzero fraction of the late
cohort without a hard insertion cliff. This is not an adequate absolute
goodput level to claim fairness or abuse resistance.

At a 17 MiB envelope the wider fixed exact control fits, retains full
utility, and materially beats the tested wider sketch in both overall
and late-cohort admissions. The dynamically growing scan controls fit
at the snapshot but incur 20 MiB of simultaneously reachable primitive
array payload at resize; dynamic FIFO incurs 24 MiB, so neither fits
that envelope throughout growth. Bucket4j's graph peaks much higher in
the snapshots; no entire-process or live-heap peak was measured.

## Short recovery is a particularly strong exact workload

With 4 seconds of recovery, the reference carries 80,000 outstanding
keyed debts at pressure-1 and approximately 1,338 after drain-late.
Both fixed exact tables and the deadline FIFO deliver 100% aggregate and
late-cohort fidelity. Dynamic exact FIFO's graph at pressure is 3.001 MiB
and falls to 0.188 MiB (seed 82). Its peak primitive array payload during
pressure-1 is 3.25 MiB. Narrow Ratebraid at 3.925 MiB admits 57.74%
of reference pressure-1 requests; wider Ratebraid at 14.425 MiB matches
aggregate count, but different individual requests can be admitted or
rejected. Bucket4j/Caffeine uses 31.632 MiB at the pressure checkpoint.

Thus large offered identity churn is insufficient justification for
approximation if the outstanding-debt horizon is short.

## Reclamation work does not disappear

In long-recovery drain-late, the scan/shrink baseline still has a median
421,991 tagged entries while the oracle has only 21,286 outstanding
debts. The 8-slot-per-attempt work budget is small under sparse traffic;
shrink depends on discovered expiry, not actual expiry. It retains 16 MiB
of primitive payload. The dynamically growing baseline also shrinks
opportunistically during rebuilding, but not during this drain phase.

The deadline FIFO reclaims a median 422,260 expired entries in the same
phase, makes six map/queue rebuilds and ~389,975 recorded moves. Its
reachable graph falls from 20.001 to 2.001 MiB. It also regrows in
pressure-2 with a 24 MiB transient array-payload high-water mark.
The fixed FIFO avoids resize peaks and finds due entries promptly but
still performs deletion work. It preallocates 6 MiB and denies on safe
overflow. Fixed scan at 16 MiB accepts every legal request in this trace
without resize work; expiry recognition still lags, so it is not
equivalent to a tightly sized cap with good reuse.

## Diagnostic p99.9 and synchronized access

Single-owner median p99.9 in microseconds, three fresh JVM forks, all
attempts, not grant-only:

| Configuration | Pressure-1 | Drain-late | Pressure-2 |
| --- | ---: | ---: | ---: |
| Dynamic exact FIFO | 25.12 | 515.57 | 2.38 |
| Fixed exact, 524,288 slots/scope | 2.80 | 64.75 | 25.22 |
| Ratebraid, width 65,536 | 41.84 | 64.50 | 38.88 |
| Bucket4j + Caffeine | 85.98 | 540.88 | 29.98 |

The dynamic FIFO drain range is 167.64–684.75 us; Ratebraid wide
drain range is 24.57–66.32 us. This is evidence that expiry/shrink can
be costly, not a controlled end-user latency speedup: the wide sketch
admits only 58.06% of reference drain-late work, versus 100% for FIFO.
The fixed exact control has comparable median drain p99.9 at full utility.
Forks exhibit large variation; do not use ratios as latency marketing.

In the separate 4-worker shared-root waves, each engine sees a different
arrival pattern from the single-owner runs (2,000 concurrent arrivals
per 100ms pressure wave). Median pressure-1 grants and wave throughput
are measured for all attempts, with no overload queue model. There are
200,000 root permits available in this phase rather than 200,999 due to
the wave clock.

| Configuration | Pressure-1 grants | Pressure-1 p99 / p99.9 (us) | Pressure-1 wave attempts/s | Drain-late p99 / p99.9 (us) | Drain-late grants |
| --- | ---: | ---: | ---: | ---: | ---: |
| Dynamic exact FIFO | 200,000 | 22.54 / 273.91 | 988,944 | 576.27 / 2,727.98 | 6,658 |
| Fixed exact, 131,072 slots/scope | 82,608 | 30.66 / 235.60 | 969,858 | 17.29 / 143.65 | 4,642 |
| Fixed exact, 524,288 slots/scope | 200,000 | 25.34 / 376.14 | 1,132,815 | 9.69 / 111.05 | 6,658 |
| Ratebraid, width 16,384 | 24,355 | 15.46 / 312.32 | 821,048 | 10.16 / 114.51 | 4,269 |
| Ratebraid, width 65,536 | 111,263 | 51.47 / 449.25 | 594,203 | 10.13 / 107.29 | 3,865 |

The shared exact monitor deliberately serializes compositional admission
against the shared root; it is not an optimized partitioned or asynchronous
implementation. Despite that, the wider fixed exact baseline is faster
on the median wave throughput while admitting more. Dynamic FIFO's
large drain tails are visible under shared locking, but Ratebraid also
denies more eligible work. No general concurrent advantage is proven.
These are diagnostic results from a shared VM, with three seeds and
no JMH warmup, not dedicated-hardware throughput confidence intervals.

## Implications and next experiment

1. Keep the product proposition on atomic, composable, bounded-state
   admission with conservation, not the claim that every exact strategy
   is impractical or that sketches are inherently faster.
2. Exact storage must account for the outstanding-debt bound, growth
   allocation, expiry scheduling, shrink policy, overflow semantics and
   synchronization. The benchmark's exact prototypes are not drop-in
   production products.
3. Investigate lifecycle-aware **bounded exact state plus a conservative
   overflow representation**, deciding how to migrate outstanding debt
   without erasing it or double charging it. Compare against the deadline
   FIFO fixed and dynamic controls; include time-driven incremental
   cleanup, explicit reserved capacity where identity/class is trusted,
   and equal-memory, equal-utility Pareto frontiers.
4. Gate any competitive claim on equal resource budgets and useful
   admissions: e.g. at least 99% of independent-reference aggregate and
   protected cohort throughput at a hard state budget, no observed
   unsafe grants, and stable tail/admission work across contraction and
   regrowth. Measure the complete JVM memory and GC, five or more
   randomized dedicated-hardware forks, end-to-end admitted/rejected
   outcomes and p99.9 in an open-loop workload. The present results do
   not meet this broad claim; 100M-identity validation remains open.
