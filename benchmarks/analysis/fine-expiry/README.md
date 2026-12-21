# Fine-grained expiry on dedicated hardware

At 120,000 offers per peak, all five seeds exceeded 95% same-request recovery at the exact 64-second refill boundary. The candidate used 11,384 fewer reachable bytes than the 4,650,104-byte ceiling from [the earlier experiment](../rotating-overflow/). Admission p99 rose in every paired run. Keep this mode opt-in.

## Exact boundary

Each row shows the median of five third-phase timing forks. The range covers the individual recovery scores. Graph measurements ran separately. All configurations use the same build, 81,920 shared exact slots, 2,048 reserved slots per keyed policy, a 65,536-slot logical ceiling and 4 × 2,048 observation counters per policy.

| Engine | Page slots | Tagged slots | Reachable bytes | Recovery | Range (%) | All p99 (µs) | All p99.9 (µs) |
|---|---:|---:|---:|---:|---:|---:|---:|
| rotating | 16 | 0 | 4,650,112 | 67.003% | 66.853–67.087 | 5.050 | 3,013.675 |
| rotating-64 | 64 | 0 | 4,536,448 | 67.018% | 66.808–67.073 | 5.377 | 2,864.074 |
| fine-16 | 16 | 31,000 | 4,640,384 | 94.819% | 94.676–94.901 | 7.744 | 304.505 |
| fine | 64 | 38,000 | 4,638,720 | 99.858% | 99.857–99.874 | 6.354 | 1,148.396 |

Larger pages alone barely changed recovery. The smaller tagged pool missed 95% in every seed. The [38,000-slot configuration](../../SHARED-POOL.md#per-tag-expiry-before-rotating-fallback) uses the savings from compact observation counters and smaller page directories. Recheck the reachable graph on other JVMs and policy counts. This limit covers the gate's object graph, excluding temporary allocations and the rest of the process.

For the five boundary replays, fine admitted 574,232 of 575,026 requests granted by the independent exact reference. Rotating admitted 385,188. Fine matched all 30,210 reference grants on the low-volume sixth route. This is an observed result for that cohort, with no service guarantee.

## Tail latency and overload

Third-phase medians below compare rotating → fine. All-call percentiles include grants and denials.

| Trace | Same-request fidelity (%) | All p99 (µs) | All p99.9 (µs) |
|---|---:|---:|---:|
| Exact boundary | 67.003 → 99.858 | 5.050 → 6.354 | 3,013.675 → 1,148.396 |
| Exact boundary, 150,000 offers | 53.462 → 82.094 | 4.980 → 6.387 | 32.620 → 90.945 |
| Overlapping peaks | 95.401 → 95.527 | 5.153 → 5.563 | 86.628 → 77.847 |
| Sustained churn | 62.277 → 74.152 | 7.687 → 13.733 | 3,017.499 → 3,019.145 |
| After drain | 99.875 → 99.997 | 4.697 → 6.456 | 79.469 → 3,015.196 |

At the target boundary, median all-call p99 increased 25.8%. The grant p99 rose from 5.257 to 6.390 µs and denial p99 from 3.817 to 4.656 µs. Grant p99.9 was 3,017.181 → 2,634.060 µs and denial p99.9 was 51.985 → 51.841 µs. The candidate's all-call p99.9 ranged from 31.717 to 2,938.054 µs. The wide spread, different grant mixes and reversals under load preclude a general p99.9 improvement claim. Explicit start-of-phase maintenance took a median 30.400 → 15.310 ms at the boundary, outside these admission timings.

## Method and audit

[SharedPoolReplay](../../src/jmh/java/io/ratebraid/benchmarks/SharedPoolReplay.java) at commit `7a02592116b39073704d9d3fcdedb3ed7d8c9e56` runs a scalar root, six route namespaces, a device policy and a tenant policy. Each request checks the root, one route, device and tenant atomically. At 10,000 virtual offers/s the first two peaks start 30 seconds apart. The boundary replay repeats the first trace with each timestamp advanced exactly 64 seconds. The heavy variant also uses this interval and adds 25% more offers per peak. Overlap rotates to another hot route at 60 seconds. Sustained churn uses fresh identities on the same hot route. Drained replays at 106 seconds.

Recovery is `oracleHits / oracle` for phase index 2. A hit requires both gates to grant the same event. The ideal reference admits independently. A separate exact ledger follows actual grants to detect unsafe admissions. Across all arms and phases there were zero observed unsafe grants in 37,800,000 timed and 7,560,000 graph attempts. See [formal scope](../../../formal/pool/README.md#fine-grained-overflow) for the conservation invariant and assumptions. The proof gives no statistical recovery bound.

The dedicated Paris EM-B112X-SSD had two Xeon E5-2620 v3 sockets. All 120 JVMs ran serially in [shuffled order](order.json), each pinned to logical CPU 4 including the JVM's own threads. OpenJDK 21 used Serial GC and a 512 MiB to 2 GiB heap. Each timing JVM warmed on a separate full replay. Wall-clock timings surround synchronous admission alone, excluding the reference, explicit maintenance, transport and queueing. This single-caller study does not measure concurrent contention. The 20 graph runs used seed 401. See [host and checksums](host.txt), [timing rows](time.csv) and [graph rows](graph.csv).

Run the audit with Python 3 from the repository root. It checks the matrix, references, unsafe counts, tail ordering, memory and strict boundary threshold. To reproduce the study, build the JMH JAR and [footprint agent](../../ARCHETYPES.md), then run the following commands with the appropriate JAR paths.

```sh
python3 benchmarks/analysis/fine-expiry/verify.py
python3 benchmarks/shared-pool-matrix.py candidate.jar footprint-agent.jar results \
  --cpu 4 --engines rotating,rotating-64,fine-16,fine --seeds 401,402,403,404,405 \
  --shapes frontier,frontier-heavy,overlap,sustained,drained
python3 benchmarks/analysis/fine-expiry/verify.py results
```

## Separate local edge probe

[ExpiryEdge.java](ExpiryEdge.java) crosses signed nanosecond wrap with 100,003 ns arrival spacing. For each initial grant it probes one nanosecond early and exactly at refill, then immediately repeats successful refills. Across both engines the [local run](local-edge.csv) had zero early grants in 1,326,122 probes and zero duplicate grants in 992,696 probes. Run with `java -cp candidate.jar benchmarks/analysis/fine-expiry/ExpiryEdge.java` on JDK 21.

This single-route test changes the policy count and measures recovery among prior grants. It is separate from the eight-policy memory comparison. Fine recovered 105,641 of 109,996 prior grants at 110,000 offers (96.04%) and 105,519 of 119,991 at 120,000 offers (87.94%). Under concentrated pressure, more obligations reach the conservative rotating fallback. The 95% target depends on the workload.
