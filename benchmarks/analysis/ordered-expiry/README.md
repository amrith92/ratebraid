# Ordered spill expiry and grouped metadata

**Keep the grouped layout experimental.** It fits 3,400 more deadlines inside the previous allocation and recovered more requests under heavy load. This run did not demonstrate lower tail latency. Dedicated hardware was unavailable. All measurements here come from a shared VM. Do not compare absolute timings with the earlier bare-metal study.

## Exact 64-second boundary

Third-phase medians of five timing JVMs, 120,000 offers per peak. The recovery range is the observed minimum and maximum. The reachable graph was measured separately.

| Variant | Slots | Bytes | Recovery | Range (%) | All p99 (µs) | All p99.9 (µs) |
|---|---:|---:|---:|---:|---:|---:|
| Rotating only | 0 | 4,650,112 | 67.029% | 66.828–67.074 | 6.663 | 560.711 |
| Prior fine expiry (#42) | 38,000 | 4,638,720 | 99.863% | 99.856–99.870 | 6.462 | 244.448 |
| Scalar FIFO | 38,000 | 4,638,696 | 99.850% | 99.840–99.864 | 8.086 | 247.315 |
| Grouped, similar slots | 37,998 | 4,588,000 | 99.520% | 99.488–99.590 | 14.858 | 473.571 |
| Grouped, same byte budget | 41,400 | 4,637,896 | 99.861% | 99.827–99.877 | 6.502 | 302.537 |

The 41,400-lane configuration stayed 824 bytes under the prior graph and exceeded 99.8% in every seed. It matched 574,194 of 575,026 independent reference grants, including 30,209 of 30,210 on the small sixth route. The prior binary matched 574,235 and 30,210 respectively. The smaller grouped layout failed the 99.8% stretch goal in every seed.

## Tail and recovery under pressure

Each pair gives prior fine expiry → grouped with 41,400 lanes. Maintenance is an explicit phase-start sweep, timed separately.

| Third phase | Fidelity (%) | All p99 (µs) | All p99.9 (µs) | Maintenance (ms) |
|---|---:|---:|---:|---:|
| Exact refill | 99.863 → 99.861 | 6.462 → 6.502 | 244.448 → 302.537 | 6.128 → 3.129 |
| Exact refill at 150k | 82.036 → 84.446 | 5.591 → 5.821 | 164.168 → 180.850 | 2.859 → 7.564 |
| Overlap | 95.497 → 95.505 | 4.819 → 4.899 | 186.790 → 207.680 | 7.611 → 10.009 |
| Sustained churn | 74.178 → 75.045 | 7.775 → 7.644 | 208.350 → 219.111 | 4.687 → 7.262 |
| After drain | 99.997 → 99.996 | 6.162 → 5.902 | 200.907 → 221.264 | 21.423 → 18.834 |

At 150k offers the larger grouped queue matched 17,391 more ideal grants in five replays. Grouping at similar slot count reached 81.956% median on that trace. The extra capacity matters. At the boundary, grant p99 rose from 6.612 to 6.723 µs and denial p99 rose from 2.695 to 2.715 µs. All-call p99.9 increased in four of five pairs. The median boundary p99 missed the proposed 5.05 µs target. The median sustained p99 was under 7.69 µs but varied from 6.302 to 32.811 µs. The heavy trace reached 141.025 µs p99 for grouped seed 405. These outliers are retained. The VM provides no isolation from other workloads. No cache or branch counter data was available, so hardware attribution and dedicated validation remain open.

## Audit

The 450 phase rows matched all 150 source JVM logs after relabeling the prior binary. No unsafe grants were observed across 47,250,000 measured timing attempts and 9,450,000 graph attempts. The latter repeat one workload seed. The [host and binary checksums](shared/host.txt), [run order](shared/order.json), [raw timing rows](shared/time.csv) and [footprints](shared/graph.csv) are included. Recompute with the following command.

```sh
python3 benchmarks/analysis/ordered-expiry/verify.py benchmarks/analysis/ordered-expiry/shared
```

## What changes in the lookup

A packed node contains one fingerprint and a link. A grouped node contains three fingerprints and a link in one 64-bit word. At equal occupancy, scanning 63 records on a miss needs 21 grouped metadata reads or 63 scalar reads. Filling 21 groups can involve noncontiguous nodes. This is a bound on the logical traversal, with no claim about physical cache misses or emitted machine instructions. Matching deadlines retain the full 96-bit representation.

The grouped payload uses 44 bytes per three records, compared with 48 for three scalar records. Allocating 41,400 lanes consumes 607,200 bytes of payload against 608,000 bytes for 38,000 scalar slots before array headers and sentinel space. Grouping delays physical reuse until the last occupied lane expires. At roughly equal slot counts that can reduce recovery. The larger configuration spends the savings on more lanes.

Both queues store one tail and count per bucket. They retain the prepared fingerprint for commit, re-read the current endpoints, recycle an expired head directly and transfer an expired prefix with one synchronization. The exact tier still rechecks placement after compaction. The free list remains synchronized. The earlier unordered layout used 64 buckets per stripe. Here both FIFO arms use 32. The cumulative change from the prior version includes this geometry change.

## Protocol

Use the [candidate source](https://github.com/amrith92/ratebraid/tree/90836557f388c9922170c01d91807e3eaf391680) and the [original fine-expiry source](https://github.com/amrith92/ratebraid/tree/7a02592116b39073704d9d3fcdedb3ed7d8c9e56). Build each JMH JAR with `./gradlew :benchmarks:jmhJar` and the [footprint agent](../../ARCHETYPES.md). The prior control used the exact #42 binary. The labels `fine` and `prior-fine` distinguish the new scalar implementation from that binary. Run from the repository root on Linux with JDK 21 and Python 3.10+.

```sh
python3 benchmarks/shared-pool-matrix.py candidate.jar footprint-agent.jar results \
  --prior-jar prior.jar --cpu 4 --engines rotating,prior-fine,fine,equal-grouped,grouped \
  --seeds 401,402,403,404,405 --shapes frontier,frontier-heavy,overlap,sustained,drained
python3 benchmarks/analysis/ordered-expiry/verify.py results
```

The [replay](../../src/jmh/java/io/ratebraid/benchmarks/SharedPoolReplay.java) checks four constraints per request across eight keyed policies and a pinned root. Peaks start at 0 and 30 virtual seconds. The third peak replays the original events exactly 64 seconds later for the boundary cases. The default is 120,000 offers per peak and the heavy case has 150,000. Other cases change the hot route at 60 seconds, keep churning fresh identities on one route, or replay the original trace after 106 seconds. The random seed fixes the requests. Private hash salts still vary between JVMs.

Fidelity is `oracleHits / oracle` in phase index 2, which credits grants only on the same requests as the independent ideal ledger. Another reference tracks actual grants for safety. Separate timing and footprint runs cover 125 warmed JVMs and 25 graph JVMs in shuffled order. Graph runs use seed 401. The memory measurement is the reachable gate object graph, excluding process overhead and transient allocations. The timer covers synchronous single-caller admission. Explicit phase-start maintenance, oracle work, network transport and queuing are excluded. Grant and denial tails are recorded separately. Differences in grant rates complicate latency comparisons.

## Additional local checks

[QueueAudit.java](QueueAudit.java) compares the queues with a deadline table across four independent clocks and eight configurations. It checks only successful queue appends, leaving fallback to the admission replay. [Eight trials](queue.csv) completed 2,000,000 operations with 12,004,480 comparisons and no mismatch. The 63-slot grouped trial spilled 85,841 times versus 61,994 for scalar. Physical fragmentation can matter in small arenas.

[OrderedEdge.java](OrderedEdge.java) probes previously granted identities one nanosecond early and at their exact deadline across signed clock wrap. It repeats successful refills immediately. [The single-route test](edge.csv) saw zero early grants in 1,994,072 probes and zero duplicate grants in 1,806,009 retries. At 120,000 offers the grouped queue recovered 108,881 of 119,990 previously granted identities (90.74%). This intentionally concentrated trace uses a different denominator and policy count. The eight-policy recovery result does not generalize to every workload.

```sh
d=benchmarks/analysis/ordered-expiry
javac -cp candidate.jar -d /tmp/ordered-classes "$d/QueueAudit.java" "$d/OrderedEdge.java"
java -cp /tmp/ordered-classes:candidate.jar io.ratebraid.core.QueueAudit
java -cp /tmp/ordered-classes:candidate.jar OrderedEdge
```

The [proof-only checks](https://github.com/amrith92/ratebraid/actions/runs/50961551653) passed before implementation. The [formal notes](../../../formal/pool/README.md#ordered-single-permit-queues) describe the abstract state, publication assumptions and negative controls.
