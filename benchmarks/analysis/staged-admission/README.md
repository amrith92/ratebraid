# Shorter shared-root holds, CPU quotas and concentrated refills

**Use the renewal split for this workload. Keep it opt-in.** The
concentrated route exceeded 95% at both tested sizes, including ten
successive returns. More traffic can be admitted within a fixed gate
graph. Shared-root stalls propagated less often. Regular admission
latency varied, and fresh-identity churn remains a weaker case.

## How to read the experiments

The first comparison used the original physical exact pool with compact
overflow. A ten-period follow-up exposed conservative losses after the
first refill. The repeat comparison trades some physical exact slots
for additional compact deadlines. Each suite compares treatments on the
same VM within a given condition. Each condition can have a different
host. Do not combine timings across machines. The controls and adverse
runs are retained.

| Profile | Logical slots per policy | Shared exact slots | Spill slots | One route, bytes | Eight keyed policies and root, bytes |
|---|---:|---:|---:|---:|---:|
| Grouped | 65,536 | 81,920 | 41,400 | 2,716,480 | 4,637,896 |
| Blocks | 65,536 | 81,920 | 42,912 | 2,711,048 | 4,637,584 |
| Compact | 98,304 | 81,920 | 72,000 | 2,688,800 | 4,632,264 |
| Renewal | 81,920 | 73,728 | 94,208 | **2,684,704** | **4,621,000** |

All use 2,048 private slots per keyed policy and 64-slot pages. Raising
the logical ceiling makes more of the physical pool accessible to a single
route. The new arena packs a tag and an exact relative timestamp into
one long. Smaller records fund the larger directory and extra slots.
The compact format can strand capacity in partial blocks. Reducing exact
capacity can hurt traffic that requires exact records, especially at
rates that cannot use the packed deadline grid.

Bytes are the instrumented, reachable gate graph for these shapes.
The data exclude JVM infrastructure, benchmark buffers and transient
allocation. The [one-route probes](repeat/boundary.csv) walk the limiter
after admission. The [multi-policy graph](repeat/graph.csv) includes
the benchmark gate and its reusable batch. See also [first graphs](first/graph.csv).
The result is specific to these bindings, budget settings and JVM layouts.

## Concentrated recovery at exactly 64 seconds

Five key sets per size, signed clock wrap, one nanosecond early,
exact refill and immediate duplicate. Recovery uses previously granted
identities. The last column counts all offers, including the ones that
could not get an initial grant. Values are medians.

| Offers | Grouped | Blocks | Compact | Renewal | Renewal, all offers |
|---|---:|---:|---:|---:|---:|
| 120,000 | 90.729% | 91.951% | 99.928% | **99.918%** | 99.891% |
| 150,000 | 71.221% | 72.214% | 99.776% | **99.886%** | 99.829% |

[Ten-period replay](repeat/renew.csv) revisits all identities every
period. Each row below summarizes 50 refills from five JVM-local key
sets. Periods are correlated. The minimum is useful for spotting drift.

| Layout and offers | Worst renewal | Median renewal | Worst all-offer acceptance | Refills at or below 95% |
|---|---:|---:|---:|---:|
| Compact 120k | 99.907% | 100% | 99.888% | 0 |
| Compact 150k | 93.600% | 98.911% | 93.487% | 20 |
| Renewal 120k | 99.908% | 100% | 99.882% | 0 |
| Renewal 150k | 99.829% | 99.968% | 99.661% | 0 |

Across [first](first/boundary.csv) and repeat boundary probes plus the
ten-period replay there were no grants in 36,213,569 early attempts
and no grants in 37,836,714 immediate duplicate attempts.

## Overlapping budgets

Each offer checked four budgets. Phase two medians from the
[repeat replay](repeat/time.csv) compare grants on the same requests
as the ideal oracle. Timings cover synchronous single-caller admission,
excluding explicit maintenance. The first experiment has [separate
timing data](first/time.csv).

| Traffic | Block recovery | Renewal recovery | Block p99 / p99.9 µs | Renewal p99 / p99.9 µs |
|---|---:|---:|---:|---:|
| 120k exact refill | 99.806% | 99.853% | 1.452 / 3.395 | 1.652 / 7.801 |
| 150k exact refill | 85.469% | 99.675% | 1.462 / 3.375 | 1.412 / 6.390 |
| Continuing fresh identities | 75.387% | 85.189% | 1.623 / 6.710 | 2.103 / 11.097 |

The more compact representation can require scanning up to 256 words
per bucket. It improved recovery and worsened single-caller p99.9 in
all three comparisons. The separate oracle following actual debits
detected **zero unsafe grants in 42.12 million offers** across the
two suites, controls and graph forks included.

## Root amplification

The staged path locks keyed stripes first, prepares them, joins the
pinned clock and probes again if that clock advanced. Once all budgets
pass, the root debit linearizes the transaction. The root is then
released while the worker finishes physical writes under the keyed
locks. Multiple roots and alternatives keep all their locks through
commit. Every path uses the same rank order within a limiter.

The [repeat stall experiment](repeat/normal-windows.csv) pauses one
worker for at least 1 ms immediately before selected keyed writes.
The second worker sees the same root. The layouts below use identical
storage. These are medians across five instrumented JVMs.

| Per 1.92 s measurement | Root first | Staged |
|---|---:|---:|
| Peer root acquisitions over 100 µs | 123 | 0 |
| Root holds over 1 ms | 120 | 0 |
| Total measured root hold | 361.63 ms | 16.38 ms |
| Peer grants completed within 100 µs | 77,674 | 80,341 |
| Peer scheduled p99.9 | 1.169 ms | 1.108 ms |

In [the first split](first/normal-windows.csv), median long peer waits
fell from 121 to zero but peer scheduled p99.9 rose from 1.77 to
2.05 ms. Shared keys and worker scheduling can still delay completion.
With no injected pause, renewal service p99.9 was 2.995 µs staged versus
3.768 µs root first. Scheduled p99.9 was 1.134 versus 1.409 ms. The
earlier block layout measured 0.870 ms scheduled and 3.120 µs service
on that runner. These are descriptive medians. A universal tail win
is unsupported. [The runnable-competitor study](first/rival-windows.csv)
covers the first split only.

## Limited CPU

The [quota comparison](repeat/quota-windows.csv) constrained two workers
to 120 ms of CPU in each 100 ms period. Both rows below use the staged
renewal layout. One busy-waits for arrivals. The other parks and uses
blocking locks. Each JVM processes every call, including late arrivals
and denials. Five fresh timing JVMs per treatment, 192,000 offers per
JVM, background compilation and full warm-up.

| Metric | Busy wait | Quota-aware |
|---|---:|---:|
| Admission p99 / p99.9 | 4.158 / 17.051 µs | 5.220 / 16.290 µs |
| Scheduled p99 / p99.9 | 39.312 / 41.425 ms | 0.067 / 0.166 ms |
| Successful offers completed within 100 µs | 92,317 | 168,160 |
| Timely grants per scheduled second | 48,082 | 87,583 |
| Whole-JVM throttled periods | 99 | 13 |

Every paired quota-aware run had lower scheduled p99.9, ranging from
0.112 to 0.874 ms. [Separate controls](first/quota-windows.csv)
identify arrival pacing as the main contributor. Disabling speculative
lock spins alone yielded 41.285 ms. Parking alone on the conventional
compact path yielded 0.109 ms, versus 0.276 ms for parking with staging
on that same VM. These busy-loop penalties do not predict the benefit
for applications already blocked on I/O. Admission p99 rose on the
repeat runner. The CPU budget is caller supplied.

## Evidence

[Harness and reproduction](../../staged-study/) · [Builder example](../../SHARED-POOL.md)
· [Proof scope](../../../formal/pool/) · [Compact queue audit](audit.csv)

The audit compared 21,758,400 deadlines during three million operations.
Lean checks arithmetic and publication rules. TLC checked 129 staged
states and rejected premature visibility, partial debit and stale
root mutations. These models do not prove the Java implementation,
recovery percentage, or a scheduling bound.
