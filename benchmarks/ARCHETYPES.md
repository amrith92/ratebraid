# Workload archetype evaluation

This protocol compares **one-permit, atomic, independently keyed rate admission**,
not API completion latency, billing, concurrency limiting, or security classification.
Use an exact local control before concluding that a bounded approximate ledger is
needed. The replay is an executable correctness/utility experiment; it is not a
dedicated-hardware latency leaderboard.

## Controls

| Engine | Matched contract and implementation |
| --- | --- |
| `primitive` | Scalar aggregates; primitive open-addressed key/debt arrays; incremental expiry of fully recovered debt; rehash drops only recovered debt. No allocation for a new identity until commit. Exclusive owner, all scopes preflight, all or none commit. No configured hard state cap. |
| `bounded` | Same exact-debt control, with preallocated fixed primitive tables per keyed policy, 70% maximum occupancy, backward-shift deletion and conservative overflow rejection. Existing live debt is never evicted. Expiry scans can lag; an overflow rejection can be conservative. The width argument is the **slot count**, not a sketch width. |
| `bucket4j` | Bucket4j 8.14.0 + Caffeine 3.2.2; scalar aggregates and per-scope caches with idle expiration at the full-recovery horizon. No buckets for absent keys on denied transactions. Clock frozen and one exclusive owner through preflight and commit. No size eviction of indebted keys. This is deliberately stronger than sequential decorators; a multi-owner implementation would need a synchronization protocol. |
| `ratebraid` | Bound API, fixed-point conservation option; pinned aggregate/class budgets; generic policies configured with depth 4, explicit sketch width and hot capacity. No remote quota call; no experimental escrow or conservation-elimination feature. |
| `pooled` | Regional cases only: ideal local exact global scalar, with all capacity available to either region. Different allocation contract; **not** Redis latency, network semantics, or an equivalent fixed-share control. |

All controls receive the same resolved canonical keys and virtual timestamps.
A separate integer token-credit oracle follows each implementation's actual
admissions and checks every grant against all applicable budgets. A second
oracle admits independently and tracks the reference legitimate cohort. A
third oracle checks the full aggregate envelope on static regional grants.
The two unbounded exact controls must agree on the decision hash and neither
may miss a legal request. Bounded modes may conservatively deny legal requests.
Do not use an unbounded exact control's history to label a different engine's
later grant unsafe. Admission decisions can differ without violating safety.

## Scenarios and policies

Rates are starts/s, with explicit bursts in the Java source. All values are
synthetic engineering examples, not traces collected from a production company.
Regional allocations intentionally use exactly representable 50/50 static shares.

| Archetype | Scenarios | Purpose / configured scopes |
| --- | --- | --- |
| Abuse containment | `abuse-clean`, `abuse-flood`, `abuse-no-signal`, `abuse-shared`, `abuse-signal-leak` | 2k/s legitimate arrivals; normal 4k/s offers or 20k/s flood. 8k/s route, 4k/s verified and open lanes; independent account 2/s and source 20/s. Randomize legitimate slots within 0.5ms blocks. Clean and flood use the same legitimate schedule and identity RNG. Shared control removes lane constraints; no-signal puts all requests into the open lane; leak tags 1% of abuse as verified. These are policy counterfactuals, not implementation wins. |
| Multi-tenant contention | `tenant-balanced`, `tenant-hot` | 20k/s offers; 10k/s service, 1k/s tenant, 2k/s resource and 10/s account. Balanced traffic across 63 tenants vs 90% noisy traffic directed to a separate hot tenant/resource. Cohort is other tenants, not a security classifier. |
| Regional ownership | `region-skew`, `region-shift` | 10k/s offers against a 10k/s aggregate (burst 1000); two 50% owners, empty start, 95:5 skew or reversal halfway through the replay. Compare fixed exact scopes to the ideal pooled scalar separately. |
| Identity pressure | `cardinality-reuse`, `cardinality-churn`, `cardinality-late-legit` | 20k/s offered, 10k/s aggregate, two independent keyed scopes with one permit every 64s and burst one; random reuse over a 50k universe or rotating keys. Late cohort is 10% of offers in the second half (unmarked in enforcement). Long recovery stresses genuinely outstanding debt rather than cumulative IDs. |
| Shared dependency | `dependency-balanced`, `dependency-batch` | 20k/s offered against 10k/s aggregate, 8k/s live and 2k/s batch start-rate entitlements plus keyed 1k/s tenant. Batch-heavy case has 2k/s live traffic, 18k/s batch. Compare live utility and stranded capacity without equating admission with completed downstream work. |

The `ArchetypeContracts` executable tests denied-transaction non-debit in each
engine; fixed-time concurrent funded/depleted composites and shared/keyed
budgets with 1/4/8 workers in Ratebraid; regional empty start and a nonoverlapping
replacement; and fixed-table deletion/expiry under randomized insertion. It
does not establish general JVM linearizability. No overlapping-member or
authenticated cross-host lease protocol is implemented by this experiment.

## Reproduce

On Java 17 or 21, from a source checkout:

```sh
./gradlew :benchmarks:jmhJar
jar=$(ls benchmarks/build/libs/*-jmh.jar)
java -Xmx512m -XX:+UseSerialGC -cp "$jar" io.ratebraid.benchmarks.ArchetypeContracts
python3 benchmarks/archetypes.py "$jar" /tmp/archetypes --seconds 5 --seeds 42,43,44
python3 benchmarks/archetypes.py "$jar" /tmp/churn \
  --scenarios cardinality-churn --attempts 1000000 --universe 10000000 \
  --widths 65536,262144,524288,1048576 --heap 2g
python3 benchmarks/archetypes.py "$jar" /tmp/late \
  --scenarios cardinality-late-legit --attempts 1000000 --universe 10000000 \
  --widths 65536,262144,524288 --fixed-slots 262144,524288,1048576 --heap 2g
```

Each configuration is a fresh JVM. Seeds rotate execution order, not internal
Ratebraid salts (which are deliberately randomized). The runner captures raw
stdout/stderr and provenance, checks equal arrival hashes across each paired
case, equal exact decisions, identical matched reference grants, and zero
observed forbidden grants. Existing output directories are rejected. Retain
every result, even adverse runs.

## What to measure

* **Safety:** zero observed unauthorized grants; no partial debit; no
  outstanding-debt eviction; no restart burst under nonoverlapping ownership.
  Existing Lean/TLA+ checks address arithmetic and bounded abstract models, not
  a full proof of the Java implementation.
* **Utility:** cohort admission fraction, independent exact oracle fidelity,
  and legal-but-denied opportunities under the engine's own granted history.
  Equal total admissions can conceal different individual decisions. Report
  all three, including offered cohort count and per-region numerator.
* **Cost:** all-attempt and allowed-only latency, p50/p99/p99.9, mean call time,
  actual wall-clock throughput on dedicated hardware, allocation B/op,
  steady/peak retained heap, and primitive-array bytes where directly known.
  The replay times calls individually including timer overhead; warmup is
  20k operations on a separate gate. Its post-GC live-heap difference with
  and without the gate includes noise and is not a retained-size measurement.
  Entries are measured only where exposed by the control. -1 means unavailable.
  Some heap deltas in the local run fell below known allocated array sizes.
  Use the instrumentation measurement below instead; do not infer hard
  peak-memory use from either post-replay footprint.
* **Operational:** state and CPU of quota infrastructure, per-request remote
  round trips, cold starts, membership/restart assumptions, and the failure
  semantics (fail-closed/fail-open, fencing, quota loss).

## Instrumented object footprint (separate from timing)

The agent uses `Instrumentation.getObjectSize` and traverses reachable instance
references from the gate with cycle detection. It counts each reached object
once, including array headers, but excludes static fields, VM infrastructure
(Class, ClassLoader, Thread, Module, method/variable handles) and reference
referents. It records excluded edges and fails on inaccessible fields rather
than silently omitting them. This is a post-replay **reachable instance graph**,
not exclusive retained heap, peak allocation, RSS, or a full JVM heap census.
The traversal itself is intentionally outside timed experiments. Use sufficient
heap for traversal metadata. The Bucket4j/Caffeine caches use strong keys and
values; the footprint logs disclose any reference-type exclusion.

```sh
jar=$(realpath "$(ls benchmarks/build/libs/*-jmh.jar)")
tmp=$(mktemp -d)
agent_class=io/ratebraid/benchmarks/ArchetypeFootprintAgent.class
(cd "$tmp" && jar xf "$jar" "$agent_class")
printf 'Manifest-Version: 1.0\nPremain-Class: io.ratebraid.benchmarks.ArchetypeFootprintAgent\n\n' > "$tmp/manifest.mf"
jar cfm "$tmp/agent.jar" "$tmp/manifest.mf" -C "$tmp" "$agent_class"
python3 benchmarks/archetype-footprint.py "$jar" "$tmp/agent.jar" /tmp/footprint
```

## Dedicated-hardware follow-up design

1. Use the replay to select configurations with matched cohort utility first.
   Compare the memory/utility frontier at fixed caps and actual debt-bearing
   populations. A 10M identity universe with 1M offers is not a 10M-active-key
   test. Scale outstanding debt to 1M/10M/100M on appropriately sized hosts,
   with an independently bounded/offline verifier, then separately test long
   churn beyond the recovery horizon. Include insertion denial, phase change,
   high-skew reuse and late-arriving cohorts without trusted classification.
2. Run a concurrent JMH suite using the above policy shapes at 1/4/8/16/32
   workers, fixed CPU/NUMA placement, 5+ independent forks/paired blocks,
   GC profiling, funded and denied paths separately. A strong exact baseline
   should serialize the shared root transaction once, use primitive counters
   or Caffeine buckets, and use ordered stripe locks for disjoint roots. Compare
   single-owner and static partitioned configurations only to their semantic
   peers. Resilience4j is a direct single-grant control, not an atomic multi-key
   equivalent. Both fixed and adaptive local escrow need separate, matched
   real-time tests with refill/grant/reclaim metrics. Use the existing
   `CompetitiveBenchmark`, `AdmissionPathBenchmark`, and escrow suites as
   component-level checks, not as substitutes for end-to-end workloads.
3. Use an open-loop sender at the work-start boundary; vary offered load
   around capacity (50/90/100/120/200%) including spikes and correlated hot keys.
   Include queue time, scheduled-arrival deadline misses, rejected work, CPU,
   GC, request completion (with a controlled backend), and legitimate
   completions/s. The primary metric is legitimate completions/s at equal
   resource budget and safety constraints, not decisions/s by itself.
4. For elastic membership and pooled regional capacity, implement an atomic
   Redis/Lua reference using compatible key placement and one owner for the
   relevant state; measure network/CPU/operational cost, then explicitly test
   unavailable store, delayed leases, owner replacement, and placement/failover.
   A work-conserving pooled allocator is a different deployment contract from
   static isolated shares; quantify utilization vs independent failure domains.
5. Use paired medians and exploratory confidence intervals over independent
   blocks; pre-register utility/latency/memory thresholds before the held-out
   runs. Absolute safety is a hard gate; improvements on latency or memory only
   count at comparable utility, with no hidden difference in rejects, class
   membership, clock, initial balances, quotas, and capacity ownership.

**Candidate acceptance gates, not claimed results:** zero forbidden modeled
and observed grants, at least 99.9% of matched exact cohort goodput, and a
material improvement (e.g. 2x retained-memory reduction or 2x workload CPU
reduction) at a fixed application deadline-miss budget. Select the thresholds
with a real adopter. These results may instead justify using a compact exact
ledger for more workloads and relegating sketches to a narrow overflow policy.

## Follow-up: dynamic cardinality

See [changing debt-bearing cardinality, lifecycle and concurrent reclamation](DYNAMIC-CARDINALITY.md) for repeated pressure/recovery cycles and specialized deadline-aware exact controls.
