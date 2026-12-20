# Single-home admission at 100M live identities

**Keep BLOCKED ahead of ROUTED for this workload.** ROUTED proves absence from its first header in some cases, conserves outstanding debt and fits the memory cap. It loses on both CPU and p99 in both matched trials. The best observed CPU cost was 1,650 ns per check, 8.25 times the 200 ns goal. The current measurements do not justify switching the default or a production rollout.

## Final implementation

The [bounded reserve scan](https://github.com/amrith92/ratebraid/commit/9d2a2cce03afe2c7998f24e6695890fd7026572d) ran against scalar BLOCKED. CPU per check increased by 10.1% and 10.5%. Wall p99 for individual grants increased by 32.5% and 34.8%. All **407,812,344** paired decisions and retry delays agreed, counting fills and turnovers. Each layout admitted the full 200M fresh requests in the two measured turnovers, denied all 7,812,344 probes and allocated zero measured owner-loop heap bytes.

| Trial | Scalar layout | CPU ns/check | p50 ns | p99 ns | p99.9 ns | CPU steal |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| [match-4](match-4.csv) | BLOCKED | 1,578 | 1,082 | 2,070 | 79,427 | 18.6% |
| [match-4](match-4.csv) | ROUTED | 1,738 | 1,175 | 2,743 | 93,441 | 18.6% |
| [match-17](match-17.csv) | BLOCKED | 1,493 | 1,032 | 1,972 | 74,139 | 17.4% |
| [match-17](match-17.csv) | ROUTED | 1,650 | 1,127 | 2,659 | 84,135 | 17.4% |

### Trial design

Each [paired JVM](../bench/RouteMatch.java) holds both ledgers at once. Each arm uses 105M ordinary slots, four owners, 64 stripes, a single daily burst-one policy and identical placement salts. It fills with 100M distinct keys, then replaces 10,000 expiring debts per tick for 10,000 ticks. Each completed tick has 100M outstanding debts. Each turnover adds 3,125,000 immediate duplicates and 781,172 pre-expiration probes. Every delay, including those during fill, is compared outside the timed region. A dropped grant, erroneous retry, or forbidden grant aborts the test. The same identities are sampled on both arms, 781,287 fresh calls on seed 4 and 781,365 on seed 17.

The arms alternate execution order each tick. Owner CPU includes result stores, callbacks and instrumentation and excludes input generation, routing and comparisons. It is divided by 103,906,172 measured checks per arm, including denials. Sampled grant wall time runs from immediately before dispatch to the callback, excluding the ingress queue. The trial covers uniform synthetic churn. It does not measure long-term behavior at 100M across multiple periods, adversarial skew, distributed quota handoff or a production fleet.

The shared x86-64 VM exposed Intel Xeon Platinum 8573C CPUs and OpenJDK 21.0.13.1. The JVM used assertions, Serial GC and a maximum heap of 4,100 MiB, with affinity to guest CPUs 4–8. Some fills and the initial full-scan trial overlapped validation on other guest CPUs. CPU steal is estimated across the allowed virtual CPUs over the measured ticks, with polling lag. All CPU and latency numbers are unadjusted. Hardware events returned ENOENT, while the software task clock was available. Dedicated hardware and hardware-counter attribution remain unverified. Compare arms within a run. Between-run changes in baseline, scheduling and JIT compilation are too large for attributing a timing change to reserve scanning alone.

### Memory

All three [footprint trials](footprint-1.csv) for the revised layout agreed. The retained heap delta was 10,058,112 bytes after GC and direct buffer pool growth was 1,260,019,584 bytes. That totals **1,270,077,696 bytes** or **12.70077696 B per live identity**, with 6,922,304 bytes to spare. The earlier full-scan layout had the same footprint. This includes the reserve, padded direct buffers, owner scratch and a 1,024-entry queue. It excludes worker threads, JVM overhead, the second benchmark arm and generated traffic. Total process RSS will be higher. At equal capacity the [previous BLOCKED trial](../block-results/footprint-1.csv) used 12.617936 B per live identity.

## Ingress after filling 100M identities

The [ingress test](../bench/Ingress.java) fills 100M identities per JVM before a single producer feeds four owners with 256 queued slots each. Each phase offers one million fresh requests and 15,625 forbidden probes, then drains. The table gives fresh requests admitted divided by offers, wall p99 from offer to callback for delivered requests, and fresh grants divided by actual elapsed time including drain. Backpressured requests are absent from p99. Offered rates are pacing targets. The CSVs include scheduled latency and drop counts. Each layout ran once in a separate JVM, so relative timings are sensitive to host stalls. Dropped fresh requests cause later occupancy to diverge. Queue results are not a second controlled 100M steady-state comparison.

| Offered phase | BLOCKED accepted | ROUTED accepted | BLOCKED p99 | ROUTED p99 | BLOCKED goodput | ROUTED goodput |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Unpaced | 4.89% | 13.53% | 9.58 ms | 6.91 ms | 408k/s | 511k/s |
| 250k/s | 99.38% | 95.10% | 3.41 ms | 4.12 ms | 248k/s | 238k/s |
| 1M/s | 85.18% | 88.19% | 2.99 ms | 2.58 ms | 851k/s | 878k/s |
| 4M/s | 59.46% | 73.26% | 2.90 ms | 3.28 ms | 2,375k/s | 1,224k/s |
| 250k/s recovery | 99.62% | 99.40% | 3.13 ms | 1.01 ms | 249k/s | 248k/s |

Raw ingress data in [queue-BLOCKED](queue-BLOCKED.csv) and [queue-ROUTED](queue-ROUTED.csv).

At the 1M/s target the revised queue delivered 881,916 fresh grants versus 851,790 for BLOCKED. Its delivered p99 improved from 2.99 to 2.58 ms, but scheduled p99 rose from 3.10 to 5.40 ms. At the 4M/s target the revised queue delivered a higher fraction yet took 599 ms versus 250 ms for the phase. Its actual goodput was lower. It would be misleading to claim a general improvement under contention. All dispatched fresh offers were admitted. The remaining offers were backpressured before admission. Every dispatched forbidden probe was denied.

## Why the first header helps less than expected

The two independent hashes in BLOCKED make the second home hard to reconstruct from a victim header. [ROUTED](../../../../docs/FIXED_PLACEMENT.md#single-home-routing-experiment) chooses seven reversible alternatives using the home and suffix. Each of the 32 presence bits describes one physical destination for a given home. A short tag can rule a candidate out. Exact matches still read the payload. A cached FIFO deadline can authorize replacement only after exact refinement on a tie. If the home has room and all relevant flags are clear, no alternate lookup is needed. Replacing a foreign row may still require a write to its own home.

These are counts from a separate instrumented replay of stripe zero, seed 4. The replay uses the full stripe size, placement salts and global clock for the 100M trace. It checks each delay against the known request schedule. Every layout saw 9,377,605 grants including fill and 304,988 forbidden probes over five turnovers. All delays matched. The trace is one stripe, not a timed full-population trial.

| Phase | BLOCKED headers / grant | ROUTED headers / grant | ROUTED skips alternate search | ROUTED single header through commit |
| --- | ---: | ---: | ---: | ---: |
| Fill | 2.000 | 1.113 | 93.46% | 93.46% |
| Turnover 1 | 2.668 | 2.399 | 23.12% | 23.41% |
| Turnover 2 | 3.313 | 2.936 | 10.50% | 8.59% |
| Turnover 3 | 3.480 | 2.882 | 11.17% | 9.14% |
| Turnover 4 | 3.552 | 2.840 | 11.71% | 9.68% |
| Turnover 5 | 3.629 | 2.830 | 11.83% | 9.83% |

The skip count requires a clear reserve mark. The single-header count includes marked homes if the reserve scan misses and no other ordinary header is touched. The latter can also be lower because of retirement. By turnover five, the owner checks for another witness before clearing an old route on 576,967 replacements. Even with fewer distinct headers, an alternate address depends on the first read. Independent loads can overlap in BLOCKED. These counts alone cannot establish the cause of latency differences.

## The reserve changes the result

First-fit placement put more pressure on the reserve. With the original 16 pairs per 512 groups, a development replay on stripe zero rejected one fresh fill request and 594 fresh turnover requests. Those results disqualify that configuration. The initial 96-row [full-scan version](https://github.com/amrith92/ratebraid/commit/4772435b6d623bc8f6de16d8686ccefe2003b7ce) eliminated those losses but scanned many unused entries. The final version stops on a never-written key word, preserving the marker across clock translation. Measured reserve lookup comparisons fell from 4,683,691 to 944,721 in turnover one and from 6,358,168 to 1,574,683 in turnover five. The two ROUTED traces have identical counts for placement, flags, ordinary header and payload lines and reserve writes.

| Logical lines per offered check | BLOCKED | ROUTED full scan | ROUTED with stop |
| --- | ---: | ---: | ---: |
| Turnover 1 | 3.896–3.897 | 4.390–4.450 | 3.814–3.875 |
| Turnover 5 | 4.897–4.904 | 5.084–5.166 | 4.348–4.430 |

The [instrumentation](../profile/route_probe.py) and [trace driver](../profile/RouteProbe.java) count distinct ordinary header and payload lines once per decision. For reserve membership scans, rows have a 16-byte stride and the heap array alignment is unknown. Add between `scan_rows / 4` and `scan_rows / 4 + 2 * reserve_scans` lines to the ordinary totals, then divide by grants plus probes. This is a conservative alignment range for those accesses. It excludes reserve insert and retire loops, object fields, address tables, queue state and scratch. Sequential comparisons do not imply independent DRAM misses. No PMU cache miss result is available.

## Conservation and limits

- [Lean](../../../../formal/lean/Packed.lean) proves rotational inversion, descriptor separation, exact update of a shared route including same-route replacement, reserve geometry and live-debt preservation given complete checked membership and an eligible victim. The reserve prefix proof covers initialization, first-fit writes, renewal, rebase and stopping at an unused slot.
- [Bit-vector checks](../../../../formal/check-packed-bits.py) verify the seven-bit mask, all 112 choice-nibble comparisons, bit isolation, nonzero encoding, injectivity and invariance of the home address after tagging a reserve key.
- [TLC](../../../../formal/tla/Routed.tla) explored 29,893 distinct states of a reduced one-home model with two alternate destinations and a reserve. All five deliberate faults were caught, covering sticky and lost bits, early grant, lost flags on rebase and live overwrite. This is the new routing model only.
- [Java tests](../../../../core/src/test/java/io/ratebraid/core/RoutedPlacementTest.java) independently rebuild the directory from physical rows, exhaust eight destinations plus 96 reserve slots, force duplicate collisions, and test key zero followed by a live row behind a cleared deadline. The proofs cover the model and selected bit operations. They assume a single owner, stable layout, monotonic clock handling and an exact caller-supplied identity. They do not establish JVM refinement, crash safety, production traffic behavior or absence of conservative refusals on arbitrary skew.

The final audit passed for 262 Lean theorems, including ten new ones. All 756 bit-vector checks, 218 Java tests and Checkstyle on the changed Java sources passed. The five-turnover trace checked 9,682,593 calls per layout, with 29,967,428 reserve key comparisons in the full-scan version and 7,197,304 after early stopping. The comparison count includes fill and probes. Logging these accesses was disabled in the timed builds.

## Earlier full-scan trials

The initial reserve lookup examined up to all 96 rows. This revision also matched 407,812,344 paired decisions and retry delays. Its CPU penalties were 11.3% and 12.1%, and its p99 penalties were 35.0% and 38.9%. The shorter scan is a measured reduction in row comparisons. The paired runs do not isolate its effect on elapsed time.

| Trial | Scalar layout | CPU ns/check | p50 ns | p99 ns | p99.9 ns | CPU steal |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| [match-4](full-scan/match-4.csv) | BLOCKED | 2,969 | 1,119 | 2,577 | 369,568 | 28.3% |
| [match-4](full-scan/match-4.csv) | ROUTED | 3,305 | 1,201 | 3,478 | 483,741 | 28.3% |
| [match-17](full-scan/match-17.csv) | BLOCKED | 1,803 | 1,079 | 2,119 | 100,753 | 20.6% |
| [match-17](full-scan/match-17.csv) | ROUTED | 2,020 | 1,147 | 2,944 | 124,729 | 20.6% |

| Offered phase | BLOCKED accepted | ROUTED accepted | BLOCKED p99 | ROUTED p99 | BLOCKED goodput | ROUTED goodput |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Unpaced | 19.87% | 34.52% | 7.14 ms | 9.05 ms | 708k/s | 500k/s |
| 250k/s | 95.54% | 87.52% | 6.84 ms | 8.80 ms | 239k/s | 206k/s |
| 1M/s | 73.85% | 54.52% | 4.83 ms | 9.16 ms | 733k/s | 459k/s |
| 4M/s | 53.12% | 68.67% | 4.13 ms | 8.94 ms | 2,098k/s | 503k/s |
| 250k/s recovery | 95.35% | 86.86% | 5.92 ms | 8.02 ms | 237k/s | 217k/s |

Raw ingress data in [queue-BLOCKED](full-scan/queue-BLOCKED.csv) and [queue-ROUTED](full-scan/queue-ROUTED.csv).

## Decision

The most useful finding is the difference between an empty table and a busy one. A one-header commit fell from 93.5% at fill to 9.8% by the fifth turnover on the traced stripe. An exact negative route test is useful, but most requests still pay for one or more dependent reads. Fewer distinct lines did not lower measured latency. The two alternative placements also distribute pressure differently, which changes reserve frequency.

Keep the experiment available for inspection. A useful next comparison on a dedicated host would keep BLOCKED's independent primary addresses and vary only the scheduling of reads and the time between issuing a load and consuming it. Capture cache misses, memory stalls, cycles and scheduled ingress p99 under the same offered load. Reducing the number of counted lines alone is a poor acceptance criterion here.

Reproduce with the [placement driver](../README.md). The CSV checker validates the accounting and paired coverage. The [trace files](lines-true.csv) and [control](lines-false.csv) permit independent recomputation.
