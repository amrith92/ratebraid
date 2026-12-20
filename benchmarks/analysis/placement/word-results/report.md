# Independent payload writes at 100M live identities

Keep WORDS opt-in. It saves **13,124,000 bytes** in the four-owner allocation and reduced owner CPU by 6.6–9.3% in the two comparisons. Neither comparison demonstrates a material p99 improvement. Churn remains 4.5–5.4 times the 200 ns CPU target.

The [implementation](https://github.com/amrith92/ratebraid/commit/a7940253edaf1d6b1a6c67736a1659140099a24b) adds WORDS to OwnedAdmission. The [layout description](../../../../docs/FIXED_PLACEMENT.md) covers bit placement, deadline reconstruction and single-owner requirements. The [driver](../README.md) describes how to rerun the tests.

## Retained storage

All measurements use 64 stripes, a static burst of one, 86,400,552,963,539 ns per debit, 105M ordinary slots, the existing reserve and a denominator of 100M live identities. Decimal bytes include the heap delta and direct memory attributed to the ledger. They exclude the surrounding service, thread stacks, JVM overhead and workload arrays. The budget is 1,277,000,000 bytes.

| Measurement | Heap B | Direct B | Total B | B per identity |
| --- | ---: | ---: | ---: | ---: |
| FIXED four owners, 1,024 queue slots | 1,064,879,720 | 210,005,952 | 1,274,885,672 | 12.748857 |
| WORDS four owners, 1,024 queue slots | 1,051,755,720 | 210,005,952 | 1,261,761,672 | 12.617617 |
| WORDS filled single owner | 1,051,789,192 | 210,005,952 | 1,261,795,144 | 12.617951 |

The four-owner allocation was measured before fill, three times in separate candidate JVMs with identical results. All slots and queue arrays are allocated up front. The scalar check measured a filled ledger. Use these controlled deltas for storage. The resident traffic driver releases a warmup ledger around its measurement and has an artificially low delta.

The old 81-bit stream sometimes spans three machine words. Moving one bit into the existing group header cuts a nominal 105M bits. An ordinary commit can overwrite two disjoint array elements. The shared lane metadata remains serialized. A 32-bit cached deadline floor requires exact fallback on close comparisons. At full ordinary pressure the fallback for precise retries can visit eight groups of 32 rows even when the reserve has space. This is a cost to test under sustained overload.

## Fresh-key churn

The prior FIXED implementation is 1730aa0. Both complete ledgers lived in one process. Each owner routed inputs once before alternating arm order per 10,000-key tick. The second seed also reversed starting order. One full turnover followed the 100M fill. Both arms granted 100M fresh debits per seed and blocked all 3,906,172 forbidden probes per seed. WORDS therefore blocked 7,812,344 out of 7,812,344 across the pairs.

| Seed | Layout | Owner CPU ns/call | Fresh p50 ns | p99 ns | p99.9 ns |
| --- | --- | ---: | ---: | ---: | ---: |
| 4 | FIXED | 1,184.9 | 903 | 2,152 | 79,613 |
| 4 | WORDS | 1,075.0 | 874 | 2,149 | 68,887 |
| 17 | FIXED | 973.9 | 830 | 3,190 | 38,896 |
| 17 | WORDS | 909.2 | 804 | 3,324 | 38,031 |

CPU includes dispatch, the callback, probes, timing and loop checks after routing. It sums four owner CPU clocks and divides by calls. Percentiles use wall time for 781,250 sampled fresh dispatches per arm. Neither includes queueing. Seed 4 p99 fell 0.14%, while seed 17 p99 rose 4.2%. Both p99.9 observations improved, with large variation between trials.

A separate single-owner scalar run took 910.3 CPU ns/call, fresh p50 781 ns and p99 1,349 ns. It admitted 100M of 100M replacements, blocked 3,906,250 probes and ended at 100M live. Across fill and turnover it recorded 1,022 reserve writes, zero full-reserve events and zero relocations. This test exercises ordinary churn more heavily than reserve pressure.

## Existing identities and renewals

Each phase ran 4M calls after a separate 100M fill. The driver checks each denial's exact retry and each due renewal's grant. No unexpected grants or denials occurred. Only the repeated one-key denial achieved sub-200 ns CPU. The small warmup used FIXED because WORDS requires wider stripes.

| Traffic | CPU ns/call | p50 ns | p99 ns |
| --- | ---: | ---: | ---: |
| Uniform resident denial | 650.4 | 686 | 1,205 |
| 90% from 4,096 hot keys | 296.3 | 260 | 1,059 |
| 4,096 hot keys | 281.5 | 282 | 503 |
| One hot key | 49.8 | 61 | 73 |
| Due renewal | 968.3 | 696 | 3,601 |

## Where time moved

Instructive 0.1.7 recorded a separate 100M scalar turnover. In the [previous profile](../profile/results/measurements.md) 4,991 of 10,843 interrupted program counters landed at the leading packed-word AND and OR. The new writer eliminates that merge. In the new [sample table](instructions.csv), C2 inlined the writer into Local.publish. Compilations 969 and 837 recorded 1,903 and 1,776 samples at a left shift by 17 immediately following the next-head indexed load. Together that is 35.6% of 10,327 samples. The shift packs the next deadline into the shared header.

A timer sample cannot establish cache misses, instruction cost or causality. No hardware performance counters were available. The next experiment should measure whether overlapping the next FIFO head load with the remaining route checks reduces that dependency. Recheck the winning head before publication. The two separate destination arrays can also increase write traffic even after removing the old merge.

## Scope of the evidence

Linux x86-64 guest, Xeon Platinum 8573C, OpenJDK 21.0.13.1, Serial GC and assertions enabled. The pair used guest CPUs 4–8. Other experiments and verification overlapped portions of both trials. Two seeds on a shared machine cannot establish a production tail guarantee. Compare within each pair. Traffic is synthetic, time is supplied, and the service has a single stable owner per stripe. Fresh keys arrived in a deterministic sequence with synchronized expirations.

The 197 Java tests passed in the standalone core and API JUnit run. Checkstyle passed on the five changed Java files. The new tests distinguish every suffix bit in one group and compare exact retry times, occupied row contents, descriptors, head caches and reserve rows against FIXED through saturation, reuse and a global clock translation.

Lean 4.19.0 checked 231 theorem audits across four modules, including five additions for lifting the cached floor, sliding, expiration, ranking and conservation on placement. Z3 4.13.3 discharged 261 bit-vector checks, including 32 lane recoveries and 32 non-interference checks. Existing TLC models passed 13 valid configurations and exposed the intended violations in all 38 fault configurations. The TLC run used a 300 MiB heap. The logical models assume serialized transitions, exhaustive lookup and a valid representation. They do not verify the JVM implementation or prove liveness, fairness or production availability.

## Queue pressure

A producer submitted one million fresh requests per stage into four owner queues with 256 slots each and lookahead eight. The ledger began with 100M live identities. Each stage drained before the next. An offered rate is a scheduling target. Producer stalls can cause bursts when it catches up. The unpaced stage ran first. The final run had all nine guest CPUs available with no competing benchmark started by this experiment.

| Offered fresh/s | Delivered | Queue rejected | Offer to callback p99 | Schedule to callback p99 |
| --- | ---: | ---: | ---: | ---: |
| Unpaced | 259,824 | 740,176 | 3.841 ms | 168.780 ms |
| 250K | 996,542 | 3,458 | 1.016 ms | 2.739 ms |
| 1M | 996,954 | 3,046 | 0.378 ms | 2.568 ms |
| 4M | 871,956 | 128,044 | 0.881 ms | 4.926 ms |
| 250K recovery | 987,073 | 12,927 | 0.803 ms | 16.220 ms |

All delivered fresh requests were granted. All 64,212 delivered forbidden probes were denied. A further 13,913 probes failed to enter the queue. Queue rejection happens before a debit. The latency columns cover delivered requests only. The unpaced stage assigns the same scheduled time to all offers, so its schedule column includes time spent submitting the burst.

In a separate [constrained trial](ingress-constrained.csv), the producer and owners shared four guest CPUs during other tests. Queue losses at 1M/s rose to 41.54%. The two configurations also differed in background load, so the change cannot be attributed solely to CPU count. Queueing and preemption remain material production risks even when each ledger decision is safe.
