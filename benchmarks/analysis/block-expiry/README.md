# Contiguous expiry metadata under shared CPU limits

**Keep the block layout opt-in.** It stores 1,512 more full deadlines
in the same budget and improves heavy-load recovery. It loses a small
amount of recovery on the original workload. The directory removes
linked metadata traversal, but the experiment cannot establish that
cache misses or dependent reads of payloads disappeared.

## Exactly 64 seconds after the first peak

Each admission checks a root, route, device and tenant. The eight
keyed policies share 81,920 exact slots, with another 2,048 reserved
per policy. Each timing JVM runs a warm-up and three peaks. The
frontier replays phase zero at +64 s after a different hot route at
+30 s. Sustained churn uses fresh identities at +60 s on the same
route. It measures continuing load, not a boundary replay.

| Phase 2 | Grouped recovery | Block recovery | Grouped p99 / p99.9 µs | Block p99 / p99.9 µs |
|---|---:|---:|---:|---:|
| 120,000 offers | 99.857% | 99.796% | 2.589 / 14.199 | 2.590 / 14.259 |
| 150,000 offers | 84.415% | 85.449% | 2.449 / 12.500 | 2.370 / 12.127 |
| Sustained, 120,000 | 75.104% | 75.512% | 3.024 / 14.332 | 2.964 / 14.259 |

These are medians of five independent [timing JVMs](time.csv) per cell
on the [recovery VM](recovery-host.txt), with [shuffled order](order.json).
Each fork scores the intersection with ideal admissions divided by
ideal admissions. The normal boundary ranges were 99.846–99.868% grouped
and 99.785–99.800% blocks. The latter clears 95% and falls just below
99.8% at the median. A second oracle followed actual admission history.
There were zero unsafe grants in 11.70 million timed and 2.34 million
graph-run requests. The single-caller timer includes both outcomes.
It excludes explicit maintenance at phase entry, which took a median
2.65 ms grouped and 2.50 ms blocks at the normal boundary.

Across all [six graph forks](graph.csv), reachable gate size was
4,637,896 bytes for 41,400 grouped slots and 4,637,584 bytes for
42,912 block slots. This measures the bound gate graph, excluding
JVM overhead, working buffers and transient allocations. Different
policy counts can change the comparison. The change also affects
bucket count, available slots and fragmentation. This is a comparison
of complete layouts with a common ceiling.

## Adversarial probes

The [deadline audit](audit.csv) found no mismatch in 18,006,720 checks
over three million operations. A [single-route test](edge.csv) on the
local VM crossed signed clock wrap, granting nothing one nanosecond early
in 1,329,333 probes and no immediate duplicates in 1,220,984 retries.
Its denominator is previously granted identities. At 120,000 offers
blocks recovered 110,312 of 119,953 (91.96%) versus 108,871 of 119,992
(90.73%) grouped. At 150,000 the results fell to 72.27% and 71.21%.
This confirms a limit to the recovery claim even at the same peak size.

A second run used the same seeds and order on a busy shared AMD EPYC
7763 VM with Debian OpenJDK 21.0.13.1. The [timing replay](replica-time.csv)
and [graph replay](replica-graph.csv) also saw zero unsafe grants across
14.04 million offers. Block recovery was 99.792%, 85.422% and 75.617%.
The graph sizes matched the hosted run. Host timing varied substantially
with concurrent work. Keep this replication separate from the hosted
latency comparison.

## Scheduled arrivals under CPU pressure

The [paced VM](paced-host.txt) ran 45 uninstrumented forks and six
diagnostic forks. Each had six measured windows after paced training.
The two busy-wait workers offered 100,000 operations per second on two
logical CPUs. Each entry includes all 192,000 measured calls per fork,
including refusals. There was no timeout or late-work shedding. Values
are medians across five forks. This first series used synchronous JIT
compilation (-Xbatch). The clock control bypassed admission.

| Condition | Layout | Service p99 / p99.9 µs | Planned arrival to completion p99 / p99.9 ms |
|---|---|---:|---:|
| No extra pressure | Clock | — | 0.004 / 0.659 |
| | Grouped | 1.649 / 5.389 | 0.018 / 4.178 |
| | Blocks | 1.663 / 4.279 | 0.161 / 4.057 |
| Runnable competitor | Clock | — | 1.986 / 3.000 |
| | Grouped | 1.700 / 4.343 | 2.355 / 7.286 |
| | Blocks | 1.628 / 4.273 | 2.009 / 6.395 |
| 1.2 CPU quota | Clock | — | 39.135 / 41.084 |
| | Grouped | 3.541 / 14.981 | 39.247 / 41.589 |
| | Blocks | 2.956 / 14.867 | 39.222 / 40.986 |

The [window data](windows.csv) show why a single ratio is misleading.
Under no extra pressure, block scheduled p99 ranged from 5.4 to 987 µs
versus 5.4 to 847 µs grouped. Blocks won three of five paired service
p99.9 comparisons. With a rival, blocks won all five service p99 pairs,
yet lost three of five scheduled p99.9 pairs. Block grants were slightly
higher in all 15 pairs. Each variant changes the mix of work. These
five-run comparisons are descriptive.

### What delayed the tail

* **Backlog.** In the slowest 0.1% by scheduled completion per limiter
  fork, 5,701 of 5,760 calls spent at least 95% of elapsed time before
  entry. For 5,644, the previous call on that worker finished late
  enough to account for at least 95% by itself. A few long service
  stalls can cause many later calls to miss their scheduled arrival.
* **Throttling.** The cgroup reported 62–66 throttled periods per JVM
  including training. All three quota variants had a median 19
  [gaps](gaps.csv) of at least 30 ms between consecutive timestamp events across both workers
  in 1.92 s. Two continuously active workers can spend 120 ms of CPU
  budget in about 60 ms of a 100 ms period. The pacing loops themselves
  consume that budget. This is a stress case, not a Kubernetes SLO.
* **Locks and compilation.** Under no extra pressure, 60 of 67
  [service calls over 1 ms](stalls.csv) overlapped a blocking JIT message.
  In the block diagnostic fork at offset 838 ms, one worker spent
  5.922 ms in the critical section with 59 µs of CPU for the whole call.
  Its peer spent 5.951 ms acquiring locks. Both overlapped compilation
  of PermitLedger.prepareFixed. Two slow calls can share one stall.
  Acquisition includes retries, time off CPU and lock waits.
* **Service versus scheduled delay.** In the block diagnostic forks,
  acquisition consumed at least half of service in 21, 38 and 82 of
  the slowest 192 calls by service for normal, rival and quota, respectively.
  The locked section dominated 84, 103 and 66. The diagnostic forks use
  probes and a separate seed. They cannot partition the primary runs.
* **GC and safepoints.** No logged GC pause or safepoint overlapped the
  measurement span in the 30 primary limiter forks. JVM log timestamps
  are approximate. Background compiler execution, runnable delays and
  host scheduling require more than point events to distinguish fully.

## Compiler and warm-up control

A second [paced runner](compiler-host.txt) ran all four treatments
in randomized order within each seed. This controls for the host within
this table. Do not compare its absolute timings to the previous VM.
Each short training pass had 160,000 offers. Each full pass had 320,000,
enough to exercise late spill paths. Both treatments trained twice before
the same fresh gate, four warm-up windows and six measured windows.
Background is the normal HotSpot compiler mode. All configurations
retain Serial GC, two busy-waiting workers, no competing thread and
no imposed quota.

| Compiler | Training | Layout | Service p99 / p99.9 µs | Scheduled p99 / p99.9 ms |
|---|---|---|---:|---:|
| Synchronous | Short | Grouped | 2.173 / 3.796 | 0.106 / 4.611 |
| Synchronous | Short | Blocks | 2.153 / 3.996 | 0.437 / 4.739 |
| Background | Short | Grouped | 2.113 / 4.046 | 0.128 / 1.826 |
| Background | Short | Blocks | 2.213 / 4.316 | 0.063 / 1.882 |
| Synchronous | Full | Grouped | 2.113 / 2.925 | 0.008 / 1.553 |
| Synchronous | Full | Blocks | 2.093 / 2.925 | 0.010 / 1.343 |
| Background | Full | Grouped | 2.073 / 3.345 | 0.010 / 1.537 |
| Background | Full | Blocks | 2.083 / 3.014 | 0.011 / 1.604 |

For blocks, all five background short forks beat their synchronous
short partners on scheduled p99.9. With full training, background
scheduled p99.9 ranged from 0.644 to 1.925 ms for blocks and 1.339 to
1.578 ms grouped. Blocks lost four of these five pairs. Treat the lower
median service p99.9 as tentative. Two block forks reached 12.06 and 16.21 µs, above every grouped fork. The most consistent improvement was
to train through spill and reclamation before reporting steady-state
numbers. Keep cold and pressure transitions visible as separate cases.

[Compiler windows](compiler.csv), [gaps](compiler-gaps.csv) and
[long calls](compiler-stalls.csv) retain the adverse samples. Recompute
the summaries with `python3 summarize.py` from this directory.

## Reproduction and safety

Use [the harness](../../block-study/) and [the proof notes](../../../formal/pool/).
The storage revision was 496d2e78551f7ef737f320847910533d37459551.
The hosted runs compiled the five affected core types and SharedPoolReplay
ahead of the pinned grouped JMH JAR from the parent experiment (SHA-256
b227fe6e1992a11f7c2aee2780781134f2ed13e74c2dfc9b8d6f3a93cf38f0b7).
Both layouts ran the same classes. No instrumentation is part of the
shipped limiter. The paced test checks adjacent duplicate grants, while
the reference-oracle counts come only from the recovery matrix.
