# Benchmarks: design principles and measured evidence

Ratebraid's objective is a sound admission decision with predictable resource
consumption, not the fastest individual bucket. Evaluate safety and composition
first, then resource use and isolation under the same capacity contract.
The guarantees matter even at moderate identity counts; a million-key replay
is a stress test of predictability, not a threshold for using the engine.

This page retains the measured evidence for the **1.0.0** release, including
adverse results and limits. A separate [1.1.0 evidence section](#source-build-evidence)
covers the later merged conservation and gateway features. It is not a network
or production load-test report.

| Principle | Evidence | Result in these workloads |
| --- | --- | --- |
| Safety | [Reference fidelity](#enforce-budgets-across-traffic-shapes) | Zero unsafe admissions observed; worst class fidelity 99.68%. |
| Composition | [Composed traffic checks](#enforce-budgets-across-traffic-shapes) and [atomic decision contract](ALGORITHMIC_DESIGN.md#composition) | Independent limits enforced together; the reference replays test the configured envelopes under 12 shapes. |
| Predictability | [Cardinality](#bounded-high-cardinality-state), [allocation and contention](#reduce-admission-overhead), [escrow](#reduce-local-contention-without-stranding-capacity) | 1M distinct keys with configured state; increasing width reduced conservative denials. Four matched mean-cost cases improved; one measured p99.9 regressed. Adaptive ownership recovered capacity under skew, with reclaim cost. |
| Isolation | [Regional entitlement and lanes](#protect-goodput-under-floods) | Verified admissions remained unchanged under a synthetic anonymous flood, given trusted separation and fixed entitlement. |

Interpret each result on its own terms: a capacity-envelope check is not a
latency measurement, configured state dimensions are not a whole-JVM memory
measurement, and admitted legitimate requests are not completed downstream work.
The [formal specification](FORMAL_VERIFICATION.md) establishes mathematical
properties under its assumptions; runtime tests and measurements establish
different evidence.

## Enforce budgets across traffic shapes

![Worst class and overall exact-oracle reference fidelity by synthetic traffic shape, with the 99% regression gate marked.](assets/benchmarks/reference-fidelity.svg)

The replay covers 12 scenarios, 72 scenario/path/seed combinations across bound,
compiled and adaptive paths. A separate exact shadow checks each actual admission,
and an exact oracle independently admits all work allowed by the configured
budgets. There were **zero unsafe admissions observed** in these trials. The
minimum overall oracle fidelity was 99.74%, and minimum class fidelity was 99.68%.
The chart zooms the vertical percentage range to show small differences.

Fidelity compares actual aggregate admissions to the oracle, within each class
and overall; it does not guarantee the same individual requests get admitted.
For example, during spiky traffic, bound-path legitimate goodput was 72.41% of
legitimate work offered, but captured 99.997% of the oracle's legitimate
admissions in that replay. Policy saturation is distinct from implementation
loss. See [traffic replay methodology](TRAFFIC_SHAPES.md).

## Protect goodput under floods

![Verified legitimate admission percentages before and during distributed anonymous flood remain nearly 100% in all three members, while anonymous legitimate admission is severely reduced.](assets/benchmarks/regional-isolation.svg)

Three independent JVM-model instances with static entitlements 50:30:20 (no
runtime allocator) share 1,000 permits/s and burst 200: verified 800/s and burst
160, anonymous 200/s and burst 40. The sustained distributed flood adds 2.4M
synthetic events over 60 logical seconds, across 65,536 source/account identities,
with offered attack load split 80:15:5. Three bound-path seeds, depth 4, width
65,536, hot capacity 4,096. Verified legitimate goodput remained about
99.85%, 99.73% and 99.58% for the three members, respectively, before and during
the flood. The anonymous class itself was saturated, admitting only 0.30%, 1.05%
and 2.43% of legitimate offered work. Static allocation does not infer attackers
or give unused capacity to hot regions.

![Legitimate admitted share of all offered legitimate requests with shared, reserved, excess and leaking eligibility lanes.](assets/benchmarks/lane-goodput.svg)

A separate three-seed replay with 40,000 extra synthetic anonymous events/s
compares a shared budget to explicitly reserved and shared/excess lanes. The
synthetic stable eligibility signal covers 95% of legitimate work. Total
legitimate goodput was 0.84% shared, 94.32% reserved and 94.33% shared/excess;
with 0.1% or 0.5% of abusive events leaking into eligibility it fell to 81.60%
or 51.24%. Open-lane legitimate traffic still competes with abuse. In the
indistinguishable control, shared/excess admitted 99.76% of abuse and 99.80% of
legitimate work: rate limiting is not classification. These are in-process
replays, not a claim to absorb a network DDoS or guarantee downstream success.
See [admission lanes](ANONYMOUS_GOODPUT.md).

## Bounded high-cardinality state

![Conservative denials per million distinct keys decrease as sketch width and primitive-array memory increase; three trials per width.](assets/benchmarks/cardinality.svg)

One million distinct synthetic keys over 60 logical seconds, each with a 1/s
rate and burst 1. Depth 4, exact-cache capacity 65,536. Each width was tested
in three independent JVMs using the published `ratebraid-core:1.0.0` JAR.

| Width | Primitive arrays per active generic policy | Conservative denials / 1M |
| ---: | ---: | ---: |
| 65,536 | 6 MiB | 2,518–2,594 |
| 131,072 | 12 MiB | 190–221 |
| 262,144 | 24 MiB | 7–15 |

Memory is calculated as depth × width × 24 bytes (debt, observation and epoch
arrays), **not measured resident heap**. It excludes hot-cache metadata, objects,
locks and JVM overhead. Distinct keys are logical events, not one million
requests/s. Collision frequency varies with key distribution and random salts.
See [tuning examples](TUNING_GUIDE.md#example-1-size-a-high-cardinality-policy).

## Reduce admission overhead

![Matched single-thread average admission cost in nanoseconds and allocation bytes per operation for the archived baseline and release.](assets/benchmarks/admission-cost.svg)

Matched single-thread JMH cases on the same runner (archived hardened baseline
versus release): hot-key mean 113.83 → 46.38 ns/op; unique-key 242.17 → 142.69;
composite 423.93 → 207.81; facade 1,780.33 → 693.83. Normalized allocation fell
from 40 to approximately 0 B/op on hot keys, 64 to approximately 0 on unique keys,
504 to 144 on composite, and 3,488 to 368 on facade. Approximately zero means
small nonzero measured allocation, not proof of allocation-free execution.

![Matched four-thread p99 and p99.9 sample-time latency in microseconds for hot, unique and composite paths.](assets/benchmarks/contention-tail.svg)

The four-thread sample-time cases show improved p99 for all three paths;
composite p99.9 fell from 187.03 to 31.97 µs. Unique-key p99.9 **increased** from
24.10 to 34.33 µs. These short JMH smoke measurements use one fork each, not a
statistical cross-machine performance study. All selected cases had zero denied
JMH events and ample configured budget; they measure successful operation cost,
not saturation, network latency or end-to-end SLOs. See
[allocation-aware admission](ALLOCATION_AWARE_ADMISSION.md) and
[contended admission](CONTENDED_ADMISSION.md).

## Reduce local contention without stranding capacity

![Offered legitimate goodput across balanced, skewed, migrating, spiky, flood and indistinguishable workloads for shared, fixed-worker and adaptive-worker modes.](assets/benchmarks/escrow-goodput.svg)

Four-worker replay with three seeds, 20 logical seconds, a root budget of 400/s
(burst 80), protected 300/s (burst 60) and open 100/s (burst 20). Nonbalanced
traffic directs 95% of events to a hot worker; the migrating workload moves the
hot worker every 2.5 seconds. Compared with fixed workers, adaptive goodput rose
from 43.70% to 99.95% under skew, 46.19% to 99.95% under migrating skew, and 39.30%
to 99.07% under spikes. Under open flood it rose from 33.10% to 80.25% but did not
eliminate contention for open-lane quota. The adaptation moves existing capacity;
it cannot manufacture permits or classify traffic.

![Four-thread JMH throughput and p99 latency for two aggregate budgets on a shared pinned path versus integrated adaptive escrow.](assets/benchmarks/escrow-performance.svg)

In one matched two-aggregate, four-thread JMH case, throughput was 4.70 versus
20.60 million operations/s and p99 was 3.36 versus 0.23 µs (no denied events in
either). The distinct forced-reclaim, small-burst case measured 42.69 µs p99 and
3.38 million attempts/s. That case is not a matched speedup comparison; it shows
why reclaim and burst shape must be tested. Escrow is an **experimental opt-in**,
not a universal tail-latency guarantee. See [escrow design](LOCAL_PERMIT_ESCROW.md).

<a id="source-build-evidence"></a>

## Gateway entitlements

What happens when the quieter gateway needs its share back? In the
[two-gateway replay](REFILL_ENTITLEMENT.md), one gateway offered 180 eligible
requests per burst. Its peer offered 20 for 60 bursts and then 50 for 140.
The earlier controller waited for the borrower to have idle permits to
return. That left the quieter gateway 30 short in each of the last 140
bursts, even as the pair used 99.70% of the service budget.

| Policy | Missed out of 7,000 after the increase | Pool used | Scheduled p99 |
| --- | ---: | ---: | ---: |
| Variable transfers with a short wait | 4,200 | 99.70% | 0.60 ms |
| Reclaim on full refill | 0 | 99.40% | 0.63 ms |
| Pooled Redis Lua | 292 | 100% | 6.05 ms |

Redis admitted requests in arrival order without reserving a share per
gateway. In a separate replay with quieter demand varying from 11 to 49,
reclamation raised that gateway's eligible acceptance from 53.16% to 100%.
Total utilization fell from 99.69% to 98.94%, and one-way peer messages
rose from 0.29 to 3.42 per 1,000 offers. Expiring loans have to be renewed.

These are medians from five runs with two gateway JVMs and one Redis
primary on a shared host. Each logical 61-second refill was replayed at
5 ms spacing. Scheduled p99 includes backlog, wake-up and waits.
The results describe this burst workload with sticky merchant ownership.
See the [replay procedure](https://github.com/amrith92/ratebraid/blob/003ed020828484eca72bb1978f3b2e9126d226b9/benchmarks/refill/README.md)
and [all run timings](https://github.com/amrith92/ratebraid/blob/003ed020828484eca72bb1978f3b2e9126d226b9/benchmarks/refill/forks.csv).

## 1.1.0 evidence

The 1.1.0 evidence below covers optional modes and separate experiments from
the historical 1.0.0 charts above. Each result is tied to its tested revision;
the figures are not all from one hardware environment or configuration.

| Evidence | Demonstrated result and scope |
| --- | --- |
| [Hosted formal verification](https://github.com/amrith92/ratebraid/actions/runs/50745909930) | 111 audited Lean theorems across the conservation and synchronization modules. Four bounded TLA+ configurations completed; seven deliberately broken configurations triggered their specified invariants. These are mathematical/abstract model checks, not a complete proof of Java. |
| [Java 17/21 builds](https://github.com/amrith92/ratebraid/actions/runs/50745909882) | Both passed, including the source-tree unit and reference-gateway integration tests; Java 21 also passed the configured traffic, lane, escrow and JMH smoke steps. Smoke timing is not a latency SLA. |
| [Conservation replays](CONSERVATION_REFINEMENT.md#historical-results-for-the-first-count-only-implementation-094491b) | Historical count-only candidate: 35,337,600 offered traffic-shape events and 144,820,800 offered lane events, with no unsafe admissions observed by their exact/shadow oracles. Separate synthetic trials; not unique people or downstream completions. |
| [Closed-partition compilation](CONSERVATION_REFINEMENT.md#tail-latency-after-parent-elimination) | In the targeted all-admitted four-thread JMH case, the elided/default-wait plan measured p99 2.63 / 1.33 µs vs physical 17.06 / 9.71 µs (forward / reverse order, three forks each). The separate mixed/keyed and short-run cases did not establish a universal improvement. |
| [Incremental escrow](SYNCHRONIZATION.md#measuring-the-work) | In the integrated paired replay, both controllers admitted 301,584 requests. Incremental used 308,146 mutex acquisitions vs adaptive-16's 341,390, but also 87,410 worker visits. These are work counters, not comparable units of elapsed latency. |

The [raw conservation evidence](https://github.com/amrith92/ratebraid/tree/6109f5df62cce5ccc3133e713e0e095b6145f75f/benchmarks/analysis/conservation-evidence)
retains adverse results, original configurations and later migration matrices.
For reproduction, the [same-checkout regression script](https://github.com/amrith92/ratebraid/blob/6109f5df62cce5ccc3133e713e0e095b6145f75f/benchmarks/run-conservation-regressions.sh)
compares legacy and conservation modes. The [competitive protocol](https://github.com/amrith92/ratebraid/blob/6109f5df62cce5ccc3133e713e0e095b6145f75f/benchmarks/COMPETITIVE.md)
defines matched single-key admitted/denied costs and two-budget trace replays
with exact controls, Bucket4j and Resilience4j where applicable. Read its
ownership, time, allocation and latency assumptions when running it.

### Lifecycle and bounded storage

[Indexed expiry (#46)](https://github.com/amrith92/ratebraid/pull/46)
exchanged some shared exact space for compact overflow and bounded tag-word
lookup. In seven paired shared-VM runs, median exact-oracle agreement for
the fresh-identity phase improved from 85.160% to 99.053%, with p99.9
12.108 → 5.619 µs. Across 84 extended churn phases the minimum agreement
was 96.17%; the combined initial and independent repeats observed no unsafe
grants across 122.4 million measured offers. These are specific synthetic
replays. The lookup bound covers indexed tag comparisons (up to 32 words),
not all admission overhead; placement, locking, maintenance and clock
translation matter. [Scope and reproducible checks](https://github.com/amrith92/ratebraid/blob/main/formal/pool/INDEXED-CERTIFICATION.md).

| Burst-one storage experiment | Demonstrated result | Trade-off |
| --- | --- | --- |
| [Exact quotient (#49)](QUOTIENT_STORAGE.md) | 100M live debts with aligned 4 ms timestamps, 962,136,680 reachable bytes | Arbitrary-time variant admitted only 79.96% of first offers at comparable cap; grid replacement p99 81.383 µs. |
| [Compacting tags (#50)](COMPACTING_TAG_INDEX.md#individual-nanosecond-arrivals-full-live-population) | 100M live debts, 962,125,400 reachable bytes; 99.927136% first-offer, 99.997772% refill, 99.854634% replacement served | Explicit extra offers fill shortfalls; refill p99 2.986 µs, replacement p99 8.295 µs. |
| [Retry-aware reserve (#51)](COMPACTING_TAG_INDEX.md#retry-aware-exact-reserve) | 71,988 of 73,194 initial misses recovered at 100M | Return p99 3.807 → 4.628 µs; p99.9 138 → 261 µs. |
| [Optimized reserve (#52)](COMPACTING_TAG_INDEX.md#optimized-reserve) | Paired seeded replays and regression checks exercise clock slides and lost hints | Hints cannot authorize a grant, nor guarantee recovery. |

Each scale run used supplied timestamps on a shared VM and measures reachable
limiter state, not JVM RSS or sustained real-time 100M identity admission.

### Clipped-refill reclamation

[PR #48](https://github.com/amrith92/ratebraid/pull/48) compared two-class
reservations with and without reclamation, seven additional mandatory keys,
200,000 offers per workload, five paired blocks on a shared two-vCPU VM.
In the concentrated and switching cases, grants rose from 60.03% and 50.25%
to 100% respectively. Concentrated p99 rose from 5.95 to 6.19 µs; the burst
case maintained 50% grants. The hot-source case improved from 60.03% to
67.52%. The aggregate-only case also paid additional overhead. A second VM
reproduced grant counts with matched salts. This is an option for class
reservations, not an individual class hard ceiling.
See [semantics](POLICY_REFERENCE.md#reclaim-unused-refill).

### Admission Bench: portable comparison

[Admission Bench 0.2](https://github.com/amrith92/admission-bench/blob/main/SPEC.md)
defines the exact unit-permit contract for service, tenant and account.
It publishes independent [results and conformance evidence](https://github.com/amrith92/admission-bench/blob/main/RESULTS.md),
including 30 sequential decisions and 1,792 recorded bounded histories across
seven configurations; all histories had a legal ordering, 904 had observed
overlap. This does not prove all schedules.

In the eight-million-offer replay (four one-million-row public Twitter cache
samples, each under two imposed policies), exact Java map, dense table,
Bucket4j/Caffeine with serialized composition, Redis Lua, and the in-process
Go transition control matched the reference. The native Go/PostgreSQL adapter
matched its separately scored 8,192-offer prefixes; do not equate that with
the full trace. The older Ratebraid retry-aware adapter missed 6,919–7,387
reference approvals across five placements of cluster 006, while no unsafe
grant was observed. These are synthetic admission policies on production
cache keys and coarse timestamps, not production admission decisions.
A restrictive policy can hide storage pressure, and a legal replacement
approval can hide a missed reference approval in aggregate counts.

The next section tests a newer Ratebraid configuration against the same
benchmark harness, not a new full seven-adapter ranking.

### Shared exact placement

For staged burst-one accounts, [shared exact placement](COMPACTING_TAG_INDEX.md#choosing-storage-for-returning-accounts)
is the recommended compacting configuration. The [comparison and raw results](https://github.com/amrith92/ratebraid/tree/main/benchmarks/shared-contention)
use [Admission Bench](https://github.com/amrith92/admission-bench/tree/5296537f6a41d61f8fe01a21942e348671736c72)
with the [optimized source build](https://github.com/amrith92/ratebraid/commit/77fc834536c3ffe80fc180ab9fac1b00bcfb2687).
Direct uses a retry reserve of eight entries per stripe. Shared uses the
same private and shared pool sizes but borrows exact pages before using
tags and has no retry reserve. The placement and reserve both differ.

**Approval accuracy.** Four one-million-offer Twitter cache samples ran
under two synthetic policies with five fresh placements each. Client IDs
stand in for tenants and whole keys for accounts. Arrivals are evenly
spaced in source order within each second. These traces contain no
production admission decisions. Shared matched all 40 million reference
decisions. Neither adapter made an unsafe grant in the replay matrix.

| Median missed approvals per run | Direct retry | Shared |
| --- | ---: | ---: |
| Twitter 006 initial, 373,624 reference approvals | 6,990 | 0 |
| Synthetic churn, 100,000 offers | 1,245 | 848 |
| Synthetic returning, 100,000 offers | 31,699 | 23,765 |
| Synthetic flash, hot route and scarce stock, each | 0 | 0 |

Direct also missed 11 and one approval in two initial cluster 001 runs.
A separate 17-million-offer comparison with identical salt sequences
matched every decision digest before and after the optimization.

**Contention.** All eight workers shared one tenant and one pinned
service, with distinct accounts. Each burst offered 100,000 requests.
Values are medians of ten closed-loop runs on a shared Linux VM with
nine visible CPUs and OpenJDK 21. They include refusals and lock wait.

| Build and adapter | Calls/s | p99 µs | p99.9 ms |
| --- | ---: | ---: | ---: |
| Earlier shared | 334,088 | 22.96 | 3.43 |
| Optimized direct retry | 492,124 | 55.85 | 2.71 |
| Optimized shared | 596,570 | 29.36 | 2.20 |

Shared p99 rose in the mixed suite. In a separate 24-run hot-tenant
test per build it fell from 32.40 to 13.78 µs. From scheduled arrival,
shared churn p99 fell from 9.99 to 6.92 ms, while all four other synthetic
cases had higher median p99. The host and the direct control varied.
These runs support the storage choice for accuracy without establishing
a general tail-latency advantage.

## Data, provenance and reproduction

All charts are generated from checked-in CSVs, not illustrative or extrapolated
values. The CI snapshot is from the successful
[release-source Java 17/21 run](https://github.com/amrith92/ratebraid/actions/runs/50460504934)
on 19 December 2026 at [`434c972`](https://github.com/amrith92/ratebraid/tree/434c97266916e8d4b754346faef101dcaa8579fb).
Java 21 ran the full replay and JMH smoke. The provenance file records artifact
IDs and SHA-256 digests, JMH summary methodology, and the fresh cardinality run.

- [Traffic shapes CSV](assets/benchmarks/data/traffic-shapes.csv)
- [Admission lanes CSV](assets/benchmarks/data/admission-lanes.csv)
- [Escrow replay CSV](assets/benchmarks/data/escrow-replay.csv)
- [JMH summary CSV](assets/benchmarks/data/jmh-summary.csv)
- [Cardinality CSV](assets/benchmarks/data/cardinality.csv)
- [Evidence provenance](assets/benchmarks/data/provenance.json)

From the repository root, install the chart dependencies and regenerate SVGs:

```sh
python3 -m pip install -r benchmarks/analysis/requirements.txt
python3 scripts/render_benchmark_charts.py
```

Use Matplotlib 3.10.8 for the published rendering; font and version changes may
alter output geometry. For running the original performance suite, see the
[benchmark reproduction README](https://github.com/amrith92/ratebraid/blob/main/benchmarks/README.md).
Compare on the same machine, JDK, offered workload, policy, contention level,
measurement mode and budget configuration. Preserve regression cases and do
not interpret a single measurement as a confidence interval or production SLA.
