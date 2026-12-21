# Dynamic debt-bearing cardinality

Follow-up to [the archetype replay](ARCHETYPES.md). The independent variable is
**outstanding debt**, not the total number of registered or seen identities.
All experiments are synthetic and use frozen logical time; the timing runs
are diagnostic shared-host measurements, not service-latency claims.

## Workload and matched contracts

Three mandatory scopes on every offer: one service-wide token bucket (10,000
starts/s, burst 1,000), an identity, and an overlapping resource (unit burst,
one permit every 4 or 64 seconds). Resources share a key for a neighboring
identity pair every eighth identity. 5% of requests after the first in each
phase revisit the last identity; the final phase revisits identities from
the first pressure phase after they have had time to recover. A randomly
selected 10% of offers form a **measurement-only** cohort; no engine gets
this information. All implementations see exactly the same request keys,
cohort assignments, and logical timestamps for each single-owner seed.

| Phase | Virtual seconds | Offers/s |
| --- | ---: | ---: |
| baseline | 5 | 200 |
| ramp | 5 | 2,000 |
| pressure-1 | 20 | 20,000 |
| drain-early | 30 | 200 |
| drain-late | 40 | 200 |
| pressure-2 | 20 | 20,000 |
| recovery-early | 30 | 200 |
| recovery-late | 40 | 200 |
| returning | 5 | 200 |

No phase-transition signal or explicit phase-triggered shrink is delivered
to any gate. Caffeine maintenance is invoked at snapshot boundaries via
its normal cleanup API, outside the per-call timing; it also performs
normal maintenance on cache operations. This favors the managed exact
control's recorded snapshots. There is no hard memory cap on its cache.

The two recovery horizons distinguish whether outstanding debt can remain
relatively small despite a large cumulative identity population. All
unbounded exact controls must match the independent reference's grants and
cohort utility; a separate oracle follows the actual admitted history of
every engine and checks all three constraints. Legal denials are relative to
that engine's own admitted history. Late-cohort ratios use only the second
half of each phase and compare with an independently admitted reference.
They do not imply a security classifier or per-user fairness guarantee.

### Baselines and memory contract

* **Exact grow**: primitive arrays, 8-slot expiry sweep per keyed scope per
  attempt (including rejects), safe rehash drops recovered debt and may shrink opportunistically. No hard cap.
* **Exact shrink**: same, plus shrink on sweep-wrap when less than 12.5% of
  slots have live tagged entries. This is ordinary traffic-driven hysteresis,
  rather than explicit phase-triggered reclamation. Sparse traffic may delay
  both recognition of expiry and shrink.
* **Exact FIFO**: stronger specialized exact alternative. One deadline
  queue per scope, reclaim due entries on each attempt with backward-shift
  map deletion, shrink when occupancy falls, grow on demand. No hard cap.
* **Fixed exact / fixed FIFO**: preallocated per-scope maps capped at 70%
  occupancy; no live-debt eviction; fail closed on a new identity when full.
  FIFO has additional bounded queue state. Slot counts are not sketch widths.
* **Bucket4j + Caffeine**: exact buckets with safe full-recovery idle expiry
  and atomic preflight/commit under exclusive ownership; no size eviction.
* **Ratebraid**: bound API, conservation ledger, depth 4, hot capacity 4096,
  explicit sketch widths; fixed generic state and pinned service-wide scope.

A primitive exact implementation is a **benchmark prototype**, not a
production-ready service library. It needs expiry scheduling, memory
admission, reclamation policies, bounded work or backpressure, concurrency
and failure semantics. It is nevertheless a strong control precisely
because these mechanisms are included and priced rather than hidden.

For the exact prototypes the reported peak array payload counts all
simultaneously reachable old and new primitive arrays during a resize
(including both keyed scopes and FIFO arrays). This is not heap high-water
mark or RSS; it excludes object headers, freed arrays not yet collected,
oracles and runtime overhead. Reachable instance graphs from separate
agent runs count each object once at phase boundaries, not peak heap.
The verifier's active-debt counts count each keyed scope separately and
exclude the pinned root. Physical entries can exceed live debt owing to
pending expiry. Sketch entries are not interpreted as exact identity counts.

Rebuild counters include map and FIFO array resize events. Scan probes
are examined sweep slots or FIFO-head checks respectively; moves include
rehash reinsertion, backward shifts and FIFO copying. These work units
are not equivalent instructions, CPU cycles or time measurements and are
not comparable to a sketch operation count. Phase p99/p99.9/max include
both grants and denials, all measured calls, and the actual expiry/resize
performed inside each gate. There is no coordinated-omission correction;
oracle work and timing array sorts are outside each timed invocation.

### Why the deadline control is exact on this workload

Each keyed budget has burst one and a fixed recovery interval H. On an
admitted request at monotonic time t, its keyed debt remains outstanding
until t+H. A key cannot be granted again before that deadline. Thus there
is exactly one FIFO entry per live map entry, and deadlines are ordered by
admission time. Reclaiming a head only when its deadline is at or before
the current time cannot release any still-spent permit. Rehash preserves
all live entries. All applicable budgets and storage availability are
preflighted before any new debit, with exclusive transaction ownership.
A bounded table rejects rather than discards outstanding debt; memory
failure is not modeled as recoverable transaction failure.

These arguments are specific to the unit-burst fixed-horizon baseline.
Arbitrary bursts, variable permit costs, heterogeneous refill, time
discontinuities, and multi-owner failure require a different expiry
strategy and additional invariants. The executable tests probe rejected
transactions, the expiry boundary, overflow, an idle gap and array
accounting. They are not a formal proof of the full Java code.

In this scenario, a service admitting at most B + R H requests over the
preceding H seconds can have at most that many debt-bearing identities
**per keyed scope**. The bound assumes each admission touches at most one
key in that scope. This is why cumulative identity cardinality is not
adequate as a sizing metric, and also why a finite exact memory bound can
still be impractically large when a horizon or parent entitlement is large.

## Concurrent extension

Four workers, one reusable batch per worker for Ratebraid, shared root and
keyed scopes. Exact controls use a monitor around the complete transaction;
this is an intentional correct baseline, not a claim that a monitor is the
fastest possible exact synchronization strategy. Every 100 ms virtual-time
wave shares one timestamp, and advances only when all workers have joined.
Audit every grant against the independent oracle: debits at the same
timestamp commute. Rejected offers are not audited for exact decision
fidelity because the actual interleaving is not known. The wave throughput
uses dispatch-to-join wall time, includes executor/barrier overhead, excludes
trace generation and verification, and is not open-loop throughput or a
ranking of general concurrent implementations.

## Reproduce

On Java 17 or 21 from the repository, build the JMH jar as described in
ARCHETYPES.md. Build the footprint agent using the instructions there.
Run each workload in a fresh JVM and retain all results.

```sh
./gradlew :benchmarks:jmhJar
jar=$(ls benchmarks/build/libs/*-jmh.jar)
java -Xmx512m -cp "$jar" io.ratebraid.benchmarks.DynamicCardinalityContracts
python3 benchmarks/dynamic-cardinality.py "$jar" /tmp/dynamic-timing
python3 benchmarks/dynamic-cardinality.py "$jar" /tmp/dynamic-footprint \
  --mode footprint --agent "$tmp/agent.jar" --seeds 82
python3 benchmarks/dynamic-concurrent.py "$jar" /tmp/dynamic-concurrent
```

See [checked-in evidence](analysis/dynamic-cardinality-evidence/README.md).
