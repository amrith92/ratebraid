# Matched admission comparisons · 23 December 2026

**Start with how much debt is live at once.** Shared placement used 10.74 MB against
408.44 MB for Bucket4j with Caffeine when the reference carried a million account debts.
For seven of eight Twitter cache replays, Bucket4j retained less memory. A dense table
was smaller and faster on the million-account test and matched every approval.
Teams with an existing dense ID space should test that option first.

**Placement matters for returning users.** The [optimized retry-aware reserve](#retry-aware-placement)
recovered 98.57% of initial refusals at the million-account sizing point, but only
3.39% in the smaller 16,384-slot returning test. Both figures are medians.

[Run a private, offline pilot](PILOT.md) · [Inspect all rows](results/) · [Review the protocol](../COMPETITIVE.md)

## One million outstanding accounts

A million possible IDs can produce a small live set. Here, one million different accounts
arrive 500 ns apart over half a second. Each returns exactly one second after its first
offer. Account i belongs to tenant i modulo 128. Service rate and burst are both 1,000,000,
tenant rate and burst are both 10,000, and each account gets one permit per second with
burst one. The reference grants both waves. At the first boundary no account has fully
refilled. This is a synthetic occupancy stress test. The shared budgets are deliberately
generous, so this case does not establish behavior under service or tenant contention.

Medians of five fresh gates. MB uses decimal units. Timings include all decisions.
Brackets show the observed range of run-level p99s in microseconds.

| Implementation | End heap MB | Missed of 2M | Repeat refusals | Call p99 µs [range] | Call p99.9 µs |
| --- | ---: | ---: | ---: | ---: | ---: |
| Dense table | 8.00 | 0 | 0 | 0.045 [0.044–0.158] | 0.152 |
| Exact map | 96.40 | 0 | 0 | 0.314 [0.299–0.447] | 13.133 |
| Bucket4j + Caffeine | 408.44 | 0 | 0 | 17.746 [4.704–18.264] | 187.036 |
| Ratebraid 1.1.0 shared | 10.74 | 947 | 468 | 1.665 [1.178–1.834] | 94.855 |

Shared placement saved 97.37% of the measured heap versus this Bucket4j adapter and 88.86% versus
the exact map. It missed **0.04735%** of reference approvals at the median, ranging from
830 to 1,017 misses. Those misses were concentrated. In every round the repeat count
equalled the first-wave misses (410–505). Each affected account had exactly one return,
so **every first-wave refusal recurred under shared placement**. The median return-wave miss count
was 479. Test the impact on individual users before accepting the aggregate rate.

The million case uses the [published sizing point](../../docs/COMPACTING_TAG_INDEX.md)
of 1,156,720 tag slots. The remaining cases in the original matrix use 16,384. This compares fixed
configurations on identical requests, without an equal-memory cap or tuning sweep.

## Retry-aware placement

**A refusal at refill depends on placement.** The original comparison used shared exact
placement. In a separate [80-run study](results/reserve.csv) on the same release,
the optimized retry-aware reserve recovered a median **98.57%** of initially refused
accounts on the million-account trace. This reproduces the effect reported in
[the original reserve study](../retry-reserve/README.md) and
[the optimization study](../optimized-reserve/README.md).

The reserve records evidence of tag collisions. On a later authorized grant it can
place the previous winner in an exact slot, freeing the tag for the other account.
A refusal never grants a permit. Both reserve modes select direct placement for eligible
accounts. The direct control bypasses shared exact pages without adding the reserve.
The [storage guide](../../docs/COMPACTING_TAG_INDEX.md#retry-aware-exact-reserve)
explains which policies qualify and why a repeat refusal remains possible.

Five fresh placements per row, with identical requests and independent randomized salts.
Each entry is a separate median, so component medians need not sum to the total. Recovery
is computed within each run as (first refusals − repeat refusals) / first refusals.
Here each account appears twice and all offers are eligible. A return miss can also hit
an account that was successful the first time.

| Million-account mode | First misses | Return misses | Repeats | Recovery | Total missed of 2M | Heap MB | p99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Shared | 447 | 454 | 447 | 0% | 900 | 10.743 | 1.155 |
| Direct | 462 | 465 | 462 | 0% | 927 | 10.730 | 1.031 |
| Retry-aware | 465 | 11 | 8 | 98.24% | 475 | 10.720 | 1.076 |
| Optimized retry-aware | 463 | 10 | 7 | 98.57% | 470 | 10.720 | 1.146 |

Shared and direct use 1,156,720 tag slots. Both reserve modes use 1,142,384 slots
and 64 exact owners per eligible stripe. These values follow the one-policy sizing
rule. The original 947-miss result and the 900 above are distinct five-run samples.
We also tested the smaller returning workload. We kept the same 50,000 accounts, deadlines
and policy and changed only the slot budget between the following two groups.

| Nominal slots | Mode | Repeats | Recovery | Total missed of 100k |
| ---: | --- | ---: | ---: | ---: |
| 16,384 | Shared | 22 | 0% | 23,739 |
| 16,384 | Direct | 49 | 0% | 31,695 |
| 16,384 | Retry-aware | 67 | 2.70% | 35,281 |
| 16,384 | Optimized | 58 | 3.39% | 35,287 |
| 65,536 | Shared | 5 | 0% | 13 |
| 65,536 | Direct | 9 | 0% | 18 |
| 65,536 | Retry-aware | 0 | 100% | 246 |
| 65,536 | Optimized | 0 | 100% | 242 |

At 65,536 slots, the optimized arm still had one repeat in one of five runs.
Its first-wave denominator was only 8–12 accounts per run. Its additional return
misses mostly affected previously successful accounts. Always compare overall and
labelled approval loss alongside recovery.

For both smaller budgets the reserve costs 3,584 nominal slots. The remaining tag
arenas have 12,800 and 61,952 positions respectively, with eight owners per eligible
stripe. To check the earlier Twitter trade-off we also replayed cluster006 with its
initial policy at the 16,384 budget. Shared placement matched every decision. The
optimized reserve missed a median 12,920 reference approvals and granted 10,147
different legal requests. Its smaller arena differs from previous experiments that
added a reserve on top of 16,384 tag slots.

Use shared placement as the starting point for mixed workloads. Compare the reserve
when the same accounts repeatedly lose at refill, and check how much other traffic
is displaced. [The offline pilot](PILOT.md#check-repeat-refusals-under-both-placements)
supports both reserve variants. Run `bash run.sh reserve > out/reserve.csv` to repeat
this comparison after setup. The [second run](results/reserve-repeat.csv) uses fresh placements.
The first Java run emitted all 80 rows before its shell wrapper reported an error
after a usage-text edit during execution. The complete wrapper ran again from a
stable copy. The audit checks both files separately. The tables above use the first run.
In the second run, median optimized recovery was 98.32% at one million accounts,
2.94% at the smaller 16,384 budget and 100% at 65,536. The latter still missed
227 total approvals versus 13 for shared placement.

## Arrival patterns from Twitter

We used all one million records in each of four [Twitter cache samples](https://github.com/twitter/cache-trace/tree/1c503676d6972d4394a360e09162149a6c00f516/samples/2020Mar).
Client ID becomes tenant. The full key becomes an independent account. We sorted stably by
second, preserved file order within ties and placed record i of n at floor(i × 10⁹ / n)
nanoseconds into that second, starting with i = 0. All request costs are one.

Initial service rates were 8,000/s for 001 and 006, 4,000/s for 002 and 1,000/s for 003,
with a tenth of that rate as burst. Each tenant had 16/s and burst four. The tight profile
uses service 500/s with burst 50 and tenant 1/s with burst one. Account rate and burst stay
at one. **The budgets and subsecond timing are imposed.** These traces contain cache access
patterns and supply no production admission decisions or legitimacy labels.

The original four adapters (shared, exact, dense and Bucket4j) matched the pinned
reference bit for bit in both profiles and all five
rounds. That is 40 million Ratebraid decisions on four million source records.
Entries below show initial / tight. Heap is the median in decimal MB.

| Cluster | Reference approvals | Bucket4j MB | Ratebraid MB | Dense MB |
| --- | ---: | ---: | ---: | ---: |
| 001 | 133,967 / 46,959 | 0.515 / 0.600 | 1.104 / 1.185 | 0.122 |
| 002 | 95,526 / 89,344 | 0.240 / 0.614 | 1.104 / 1.185 | 0.199 |
| 003 | 498,256 / 271,404 | 0.077 / 0.103 | 1.104 / 1.185 | 0.799 |
| 006 | 373,624 / 39,692 | 1.728 / 0.338 | 1.104 / 1.185 | 1.092 |

Expiry can keep the Bucket4j working set small. The dense control receives preassigned
integer IDs and pays no dictionary cost. The exact map retains every touched identity.
The tested Bucket4j adapter expires entries after one full refill horizon of inactivity.
It uses a frozen clock and one owner to check and consume several independent buckets.
Do not use that sequence with unsynchronized writers.

## When the shared configuration loses approvals

[All 280 three-budget runs](results/three.csv) include the following 100,000-offer
synthetic cases from Admission Bench. The three exact controls agreed throughout.
The two timings are separate medians of all-call p99 in microseconds.

| Workload | Reference approvals | Shared misses [range] | Shared repeats | Shared p99 | Bucket4j p99 |
| --- | ---: | ---: | ---: | ---: | ---: |
| Churn | 100,000 | 844 [834–867] | 0 | 1.398 | 3.377 |
| Returning | 100,000 | 23,757 [23,732–23,804] | 23 | 1.374 | 3.250 |
| Flash | 19,499 | 0 [0–1] | 0 | 0.808 | 4.687 |
| Hot route | 10,999 | 0 | 0 | 0.694 | 1.686 |
| Scarce stock | 500 | 0 | 0 | 0.589 | 0.485 |

Returning cycles 50,000 accounts through a second wave at refill. Losing almost a quarter
of approvals makes this configuration a poor choice for that workload. In two flash rounds
one missed approval was offset by a different legal grant. Counting only total throughput
would hide the difference. On scarce stock, Bucket4j also used less memory (0.258 vs 1.104 MB).

## Two budgets from the original protocol

The [100k](results/two-100000.csv) and [1M](results/two-1000000.csv) files use the original
conservation-ledger configuration, separate from the shared configuration above. Each row
uses a new JVM with a 2 GiB maximum heap and Serial GC. Five paired seeds (42–46) per shape
and size give 90 runs. Attempts and key universe both equal the indicated size. Every tenth
offer is designated legitimate from a disjoint pool. See [limits and generation](../COMPETITIVE.md#two-budgets).

| Offers | Shape | Median legitimate approvals, exact / Ratebraid | Ratebraid matching decision hashes out of 5 | Median p99 µs, exact / Ratebraid / Bucket4j |
| --- | --- | ---: | ---: | ---: |
| 100k | Hot | 8,470 / 8,470 | 5 | 1.016 / 6.166 / 33.364 |
| 100k | Uniform | 4,616 / 4,616 | 1 | 1.727 / 9.709 / 42.325 |
| 100k | Rotating | 4,627 / 4,627 | 3 | 1.750 / 8.919 / 42.205 |
| 1M | Hot | 98,086 / 98,086 | 4 | 0.655 / 1.696 / 3.302 |
| 1M | Uniform | 49,546 / 49,545 | 0 | 0.934 / 1.761 / 6.204 |
| 1M | Rotating | 49,552 / 49,552 | 0 | 0.631 / 1.761 / 5.676 |

Both exact controls agreed in every pairing. Legal denials are measured against the
candidate's own history. The heap delta after forced collections is a different measure
from the reachable graph above. These timings include cold calls.

## Scheduled arrival to decision

[100 paced replays](results/paced.csv) use a separate 2 GiB JVM per round, rotate
adapter order and retain all offers. A single caller waits for each deadline. The clock
supplied to the limiter remains the scheduled time. A start over 100 µs behind schedule
counts as late. Median p99s below are in **milliseconds**, including host scheduling
and backlog. Late counts are medians out of 100,000 offers.

| Workload | Dense | Exact | Bucket4j | Shared [range] | Shared late starts |
| --- | ---: | ---: | ---: | ---: | ---: |
| Churn | 1.525 | 2.471 | 40.169 | 5.387 [2.094–63.503] | 38,940 |
| Returning | 2.215 | 2.580 | 23.410 | 4.213 [1.464–77.758] | 35,185 |
| Flash | 2.759 | 11.582 | 19.460 | 2.953 [0.610–10.682] | 69,803 |
| Hot route | 2.362 | 2.657 | 1.787 | 2.413 [1.967–24.789] | 29,995 |
| Scarce stock | 2.428 | 2.694 | 2.212 | 2.168 [1.675–4.459] | 29,720 |

On hot route, Bucket4j had a lower median scheduled p99 despite a higher call p99 in
the separate logical replay. The variability and late starts make a speed ranking fragile.
On returning, the compared adapters also admit substantially different amounts of work.

## Single-key contention smoke test

The [single-key results](results/single-key.csv) separate fully funded and exhausted
outcomes at one and four threads. JMH 1.37 checks every outcome. The score column gives
mean sampled ns/op or throughput in ops/s. Allocation is normalized bytes per operation.
This short check uses one fork, two 500 ms warmups and three 500 ms measurements per case.
The [full protocol](../COMPETITIVE.md) calls for five longer forks. Use those on a quiet
host for performance claims. Resilience4j 2.3.0 is only a single-key control here.

| Engine | 1 thread grant p99 µs | 1 thread refusal p99 µs | 4 threads grant p99 µs | 4 threads refusal p99 µs |
| --- | ---: | ---: | ---: | ---: |
| Exact | 0.087 | 0.086 | 49.615 | 42.994 |
| Bucket4j | 0.223 | 0.211 | 17.536 | 15.552 |
| Resilience4j | 0.206 | 0.266 | 0.256 | 0.491 |
| Ratebraid | 0.147 | 0.164 | 39.588 | 1.822 |

The contended grant tail is an adverse result against both libraries. This case uses
a pinned budget and exercises no high-cardinality placement. Closed-loop samples omit
queueing, and short runs on a shared host are sensitive to scheduling.

## Method and limits

- Shared Linux host, one visible socket, nine virtual CPUs reporting Intel Xeon Platinum
  8573C, OpenJDK 21.0.13.1. No affinity or exclusive CPU reservation. Treat timings as
  exploratory, especially tails and the first calls. The ranges describe these runs
  only. They do not estimate uncertainty across teams, deployments or machines.
- Three-budget and pilot code uses [the 1.1.0 release](https://repo.maven.apache.org/maven2/io/github/amrith92/ratebraid-core/1.1.0/),
  Bucket4j 8.14.0, Caffeine 3.2.2 and [Admission Bench at 5296537](https://github.com/amrith92/admission-bench/tree/5296537f6a41d61f8fe01a21942e348671736c72).
  The two-budget run used [source at 868c75b](https://github.com/amrith92/ratebraid/tree/868c75b3e3d88c4ddb451263ad3ee62b80413762)
  from the shared-placement merge. The reproduction script uses the released core for both.
- [Matched.java](Matched.java) uses one JVM per workload with a 6 GiB heap limit.
  Both profiles of a cluster share a JVM. The separate reserve study runs its four cases in one JVM. Order starts with a seeded shuffle and rotates
  across rounds. Each engine warms up on up to 50,000 requests, discards that gate,
  requests GC, then starts full with a fresh gate. Randomized internal placement can vary.
  Timings include timer overhead and exclude parsing, sorting, audit and pre-call queues.
  Calls use the scheduled clock even when wall time differs. No backend is simulated.
- Reachable heap is the end-of-trace object graph from the adapter using the Java agent,
  counting shared objects once. It excludes input dictionaries, the verifier, statics,
  VM infrastructure, native memory and transient allocation. It is neither a peak nor
  process RSS. The liveDebts field counts non-full service, tenant and account balances
  in an exact replay of that candidate's grants. The graph can include expired entries
  awaiting cleanup. Policy and adapter costs are included.
- Safety is checked against each candidate's own grant history by both integer balance
  and dense deadline auditors. A separate greedy reference determines matching, missed
  and extra grants. A repeat refusal is another denial on an eligible opportunity for the
  same account without an intervening eligible success. No unsafe grant was observed.
- [Conformance histories](results/histories.csv) cover six sequential cases and
  128 concurrent histories per original adapter. Of the Ratebraid variants, only shared
  placement was tested for concurrency here. The independent checker found a legal ordering
  for all 512 histories. Recorded overlaps occurred in 85 shared, 123 Bucket4j, 15 exact
  and 3 dense histories. Shared placement uses one batch per caller. The controls use an
  external lock. Boundary probes check for partial debit after each kind of rejection.
  These are bounded tests. They cannot establish correctness for every execution.

## Reproduce

From this directory use Linux, Bash, a full JDK 21, Python 3.10+, curl, tar,
sha256sum, awk and sed. The public run fetches checksummed inputs and writes a fresh
directory under out. Keep the host free of other work. See [run.sh](run.sh) for JVM flags.

```bash
bash run.sh prepare
python3 check.py          # verify the checked-in replays, reference hashes and histories
python3 test_pilot.py
bash reproduce.sh         # rerun both composed studies and scheduled replays
```

The [Admission Bench workload source](https://github.com/amrith92/admission-bench/blob/5296537f6a41d61f8fe01a21942e348671736c72/Workload.java)
specifies the synthetic clocks and budgets. The [adapter source](Matched.java) specifies
the pinned service, shared exact storage, staged admission and tag capacity.
A successful check validates the recorded counters, control agreement and history witnesses.
Replay the inputs to independently generate decisions. No private pilot input is included.

Run `bash single-key.sh` separately for the short JMH matrix. This convenience script
uses the repository Gradle build. The reported run compiled the same benchmark with
JMH's annotation processor and used the released 1.1.0 JAR directly. The CSV records
the summary metrics for all 32 cases. The script keeps the original JSON locally.
