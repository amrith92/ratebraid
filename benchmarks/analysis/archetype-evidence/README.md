# Archetype validation — source build 02c31f4

21 December 2026. Tested main revision
[02c31f445dbccf3b9765737b1b696ca92f91b089](https://github.com/amrith92/ratebraid/tree/02c31f445dbccf3b9765737b1b696ca92f91b089).
The evidence is exploratory, single-owner, synthetic virtual-time replay on a
shared execution host; not a release claim or a dedicated-hardware latency ranking.

## Findings

All 177 measured replay JVM cases (66,180,000 offered events across engines,
seeds and configurations; not distinct users or production requests) had **zero
observed unsafe admissions**, including the regional global-envelope check.
Unbounded exact controls matched decision hashes on every paired case. The
18 concurrent fixed-time contract trials, plus distinct denied-transaction,
regional restart and bounded-table checks, passed. These are empirical tests,
not exhaustive verification of concurrent Java or a guarantee about production
success.

| Archetype | Representative measured result (median of three seeds, 5 logical seconds unless noted) | Interpretation |
| --- | --- | --- |
| Authentication | 10,000/10,000 legitimate admitted in both clean and flood. Shared capacity 4,070/10,000; all open with no trusted signal 1,998/10,000; 1% abuse misclassification 10,000/10,000. | Trusted-lane isolation works in this configured envelope; all matched exact controls achieve the same result. Fallback without classification is not isolation. The 1% leak did not saturate the protected quota. |
| Multi-tenant | 10,000/10,000 other-tenant requests admitted under the hot-tenant scenario; 15,099 total. | Independent scope enforcement; the other tenants use separate resource keys in this synthetic trace. No guarantee of protection under an exhausted common resource. Exact controls match. |
| Regional | Fixed allocations deliver 27,498/50,000 offers in skew, 27,997/50,000 with a midpoint shift, versus 49,999 for the ideal pooled control. | Static entitlements preserve each region's capacity; roughly 44–45% of potential use is stranded. Pooling is not the same contract and no networked store was measured. |
| High cardinality | 100k-offer reuse replay had 99.15% aggregate exact-oracle fidelity; rotating case had 100% total count but median 2,532 legal denials. At 1M offers, fixed-width sketch fidelity falls sharply (below). | Aggregate count alone hides displaced requests. Key recovery horizon and live debt matter more than total identity universe. |
| Shared dependency | 10,000/10,000 live requests under batch pressure, 20,199 total of 100,000 offered; matched controls equal. | Hard reservations preserve live starts in this envelope, but strand unused live quota. Not downstream completion goodput. |

## Long recovery, rotating identities

1M offers at 20k/s (50 logical seconds), 10M key universe, one permit
per 64 seconds and burst one in **each of two independent keyed scopes**,
10k/s aggregate with burst 1000. The reference admits 500,999; at most this
many debt-bearing identities per scope, not 1M or 10M active identities.
All offered work counts as legitimate in this case.

The footprint column is an instrumented reachable-instance graph at the end
of an independent seed-42 replay, not arithmetic over heap deltas. Repeated
seeds 43/44 agree exactly on the footprint bytes for the 524,288 Ratebraid,
primitive, bounded exact 1,048,576-slot and Bucket4j configurations. The
two repeated Ratebraid footprint replays grant one or two fewer requests
than the paired independent exact count. Sketch salts are independently random.

| Implementation | Config (per keyed policy) | Median grants | Same-history legal denials (median) | Reachable graph MiB |
| --- | ---: | ---: | ---: | ---: |
| Primitive exact | Resizes, safe expiry | 500,999 | 0 | 32.001 |
| Bucket4j/Caffeine | Safe recovery-horizon idle expiry | 500,999 | 0 | 397.880 |
| Ratebraid | width 65,536, hot 4,096 | 131,373 | 808,392 | 14.425 |
| Ratebraid | width 262,144, hot 4,096 | 427,367 | 326,135 | 56.425 |
| Ratebraid | width 524,288, hot 4,096 | 500,999 | 48,603 | 112.425 |
| Ratebraid | width 1,048,576, hot 4,096 | 500,999 | 5,049 | 224.425 |
| Fixed exact | 524,288 slots | 367,001* | 267,996* | 16.001 |
| Fixed exact | 1,048,576 slots | 500,999* | 0* | 32.001 |

*Fixed-exact timing and grant counts are from the late-cohort replay below;
the offers, budgets and keys are the same apart from the measurement cohort.
The graph run used the rotating (all-legitimate) trace. No classification
was supplied to either engine.

Width 524,288 reaches approximate aggregate-count parity and has a **3.54x
smaller reachable graph than Bucket4j/Caffeine**, but a **3.51x larger graph
than the primitive exact control**, and conservatively rejects legal
opportunities. This is not a competitive win at matched individual exactness.
A bounded primitive control at 32 MiB also delivers full reference utility.
At 65,536 width, Ratebraid tracks substantially less utility than an exact
control with a nearby, slightly larger 16 MiB graph. At the tested state
densities, sketch compression is not the best local representation.

An additional one-seed 1.6M-offer / 80s replay crosses the 64s identity recovery
horizon: all three implementations grant 800,999 overall at Ratebraid width
1,048,576, with 30,137 conservative legal denials in that Ratebraid run. It is
not a memory proof or a statistically replicated timing result.

## Late arrivals: aggregate count is not equitable access

Same 1M-offer trace, with 10% of arrivals in the second half labeled as a
measurement-only legitimate cohort; no trusted distinction is supplied to
admission. Fidelity is the median of per-seed cohort grants / independently
admitted oracle cohort grants (not division of separately calculated medians).

| Engine | Configuration | Late-cohort oracle fidelity |
| --- | ---: | ---: |
| Ratebraid | width 65,536 | 2.62% |
| Ratebraid | width 262,144 | 70.05% |
| Ratebraid | width 524,288 | 99.84% |
| Ratebraid | width 1,048,576 | 100.03% (lowest seed 99.90%) |
| Fixed exact | 262,144 slots | 0% |
| Fixed exact | 524,288 slots | 46.55% |
| Fixed exact | 1,048,576 slots | 100% |
| Primitive exact and Bucket4j | Unbounded, safe expiry | 100% |

A ratio slightly above 100% is possible: conservative denials can displace
other legal arrivals, giving this measurement-only cohort a larger share of
later capacity. It does not mean Ratebraid manufactured permits. Wide-sketch
cohort totals do not mean those same individual requests were served.
The fixed table rejects new keys when its table is at the occupancy ceiling;
it cannot evict still-indebted keys. Its 32 MiB configuration meets the full
exact cohort reference in this workload. Neither an approximate sketch nor
capacity-bounded exact state can classify unmarked legitimate traffic.

## Other measured footprints

Post-replay instance graph, seed 42, five-second representative cases:

| Scenario | Primitive exact | Bucket4j/Caffeine | Ratebraid (65,536 width) |
| --- | ---: | ---: | ---: |
| Authentication flood | 140,112 B | 9,631,192 B | 12,982,536 B |
| Hot tenant | 9,512 B | 1,310,352 B | 19,470,456 B |
| Regional shift | 344 B | 960 B | 5,120 B |
| Dependency batch pressure | 928 B | 56,392 B | 6,493,280 B |

These are gate-root reachable instance graphs, not full application memory.
They expose the cost of reserving generic sketch storage per keyed policy
when few keys carry outstanding debt. See exclusions files (no inaccessible
instance fields were silently ignored).

## Diagnostic timing, not a performance ranking

In the final late-cohort replay, the median all-attempt p99 was 0.879 us for
primitive exact, 18.252 us for Bucket4j/Caffeine, 3.293 us for Ratebraid width
524,288, and 0.846 us for fixed exact 1,048,576 slots. Each is from three
fresh JVMs on the same shared host, separately timed one-owner calls after
a short warmup. These numbers include timer and VM effects, differ between
batches, and exclude queues/network. No absolute tail-latency claim or
dedicated-hardware speedup follows. Heap deltas are retained for audit but
are not fit for memory comparison: some were smaller than known array
allocations. Use the instrumented graph measurements instead.

## Provenance and limitations

- CPU reported by the guest: Intel Xeon Platinum 8573C, 9 available logical
  processors, shared/non-dedicated Linux 6.18.64. No CPU/socket isolation.
  OpenJDK 21.0.13.1, Serial GC, ECJ 3.40.0 compiled Java 17-compatible classes.
  The repository's pinned SnakeYAML 2.2, Bucket4j 8.14.0 and Caffeine 3.2.2
  are recorded by SHA-256. An initial compile used SnakeYAML 2.4; bytewise
  comparison with 2.2 before subsequent benchmark edits showed identical
  class files. YAML loading is not used by these bound-API replays.
- Matrix-final is the randomized-slot corrected experiment. An excluded
  exploratory run used deterministic legitimate arrival positions that aligned
  with refill periods; the results for unclassified traffic were biased.
  The initial 50-second cardinality run used a 2x recovery-horizon idle cache
  expiry; no identity could recover within 50s. The later mid-width, expiry,
  late-cohort, and footprint runs use full-recovery-horizon idle expiry.
  Addition of the fixed-table variant did not change the admission contract
  of the existing controls. The final source reproduces the corrected
  workload definitions; timing need not reproduce.
- The [main formal workflow](https://github.com/amrith92/ratebraid/actions/runs/50776882302)
  passed 111 audited Lean theorems and four bounded TLC configurations
  (536,687; 93,875; 320; 1,311 distinct states per configuration),
  including deliberate broken-model checks. Proof/model scope is not the
  whole Java implementation. The main Java 17 build passed; the Java 21
  workflow [failed](https://github.com/amrith92/ratebraid/actions/runs/50776882267)
  during dependency resolution (Maven Central HTTP 429), not in a test.
  The new source was compiled locally with the real dependencies; this is
  not a full Gradle test run or an independent Lean/TLC rerun.
- No dedicated server was rented for this work. No actual HTTP backend,
  networked quota store, real production trace, dynamic regional allocator
  or multi-socket benchmark is exercised. See [protocol](../../ARCHETYPES.md)
  for the dedicated/open-loop, Redis, failure and further scaling tests.
- Replays use bound, pre-resolved keys; policy matching and HMAC key
  canonicalization are outside timing. Identity universe is not live state.

## Direction

The evidence supports retaining the atomic admission and conservation
contract, and favors a compact exact-first representation (safe expiration,
hard-cap overflow and separately evaluated approximation) over preallocating
large sketches for every policy. Before changing default behavior, verify
no loss or duplication of debt during storage-path transitions, demonstrate
bounded allocation cost and class-specific utility under adversarial churn,
and pair the dedicated contention experiments with the strongest exact
competing implementation. A universal advantage is not established.
