# Admission at 100 million identities

RATEBRAID   /   OWNER-LOCAL LEDGER   /   20 DECEMBER 2026

At 12.7492 bytes per identity the optimized FIXED layout met the 12.77-byte budget. Its paired CPU cost was 876 ns in the first full turnover and 1,388 ns in the second. These are 4.38× and 6.94× the 200 ns target. Even the median fresh admission exceeds 200 ns. No eligible replacement was refused and every forbidden probe was blocked in both comparisons.

## 01   Two paired turnovers

| Run and revision | CPU ns/check | p50 ns | p99 ns | p99.9 ns | Blocked |
| --- | ---: | ---: | ---: | ---: | ---: |
| Seed 4 · previous | 1,101 | 912 | 2,356 | 70,532 | 3,906,172 |
| Seed 4 · optimized | 876 | 735 | 1,668 | 47,351 | 3,906,172 |
| Seed 17 · previous | 3,451 | 1,309 | 16,681 | 146,571 | 3,906,172 |
| Seed 17 · optimized | 1,388 | 959 | 3,691 | 81,865 | 3,906,172 |

Changes versus revision 6d05b06 were -20.5% CPU and -29.2% p99 at seed 4. Seed 17 yielded -59.8% CPU and -77.9% p99. Seed 4 overlapped other validation jobs. Seed 17 changed keys and placement salts, reversed the initial serving order and ran after the other benchmark processes finished. The guest remained shared. The second run was slower even with the other jobs stopped. Key distribution, salts, order and host scheduling all changed together. The direction is consistent between these trials. Neither a specific speedup factor nor the cause of the difference is established.

Each arm started with 100M simultaneous debits, replaced all 100M on a synthetic daily clock and probed duplicates and next-tick early arrivals. Each JVM held two independent tables. Four workers alternated service order every 10,000 fresh keys. Each comparison performed one turnover after filling. This is a synthetic steady-cardinality workload with synchronized expiration. It excludes request transport, owner migration and failover. CPU is summed owner thread time per check including probes, callbacks, assertions and sampling after input routing. Percentiles time 781,250 sampled fresh calls per arm. No throughput-derived latency or division by worker count is used.

| 5.12M seed | Previous CPU ns | New CPU ns | Previous p99 ns | New p99 ns | p99 change |
| --- | ---: | ---: | ---: | ---: | ---: |
| 11 | 767 | 703 | 2,029 | 1,836 | -9.5% |
| 12 | 869 | 837 | 3,154 | 2,397 | -24.0% |
| 13 | 1,604 | 1,585 | 6,797 | 7,009 | +3.1% |
| 14 | 831 | 801 | 2,437 | 2,132 | -12.5% |

CPU fell on all four smaller paired runs. Tail latency improved on three. Seed 13 regressed and two runs also had worse p99.9. Two full trials and four smaller trials are insufficient for a production latency guarantee.

## 02   What changed in the ledger

A static burst-one policy and one stable owner per stripe are required. Both home headers remain on the ordinary path. When their routing fields are clear the search can skip alternate decoding. Each home descriptor now holds one exact reserve marker in bit 63. Reusing a reserve row checks up to 15 siblings before clearing the former marker. The fixed owner keeps the selected descriptor through commit and reuses the known occupancy on tag matches. Regional links change other groups. The daily geometry writes the 34-bit key suffix remainder and 47-bit deadline together across two or three array words. The tag byte is written directly.

The timestamp now stores an absolute residue. A group may advance its origin without editing any row when the oldest resident and newest deadline fit the same decoding interval. Otherwise, the slow path checks every occupied row and clamps only deadlines that have been fully paid. Global clock translation still rewrites rows. This can change the ranking of expired candidates and the number of reserve insertions.

| Instrumented operations/check | Previous | Marker + fused row | Plus sliding origin | Change |
| --- | ---: | ---: | ---: | ---: |
| 64-bit header reads | 20.409 | 17.138 | 17.147 | -16.0% |
| 64-bit header writes | 3.883 | 2.921 | 2.920 | -24.8% |
| Direct tag-byte writes | 0.000 | 0.962 | 0.962 | new |
| Route digit decodes | 4.337 | 4.018 | 3.994 | -7.9% |
| Separate reserve-directory reads | 1.000 | 0.000 | 0.000 | -100.0% |
| Packed-word reads | 11.395 | 10.201 | 3.773 | -66.9% |
| Packed-word writes | 6.333 | 5.379 | 2.165 | -65.8% |
| Groups scanned for a tag | 2.569 | 2.569 | 2.560 | -0.4% |

Counters came from a separate single-owner run with 103,906,250 checks. Header reads can share a single line. Java field and word counts cannot establish cache misses or DRAM traffic. The baseline moved 6,071,956 group origins with a row loop. The final version advanced 6,439,851 origins without a sweep during the measured turnover. Randomized tests separately exercise unordered and long-gap recovery. The intermediate arm also includes descriptor reuse. Most of the packed-word reduction comes from advancing origins without sweeping. The lookup still scans about 2.56 groups per check. Its counts isolate the incremental effect of sliding the time origin.

## 03   Hardware and sampling limits

| Random working set | One chain ns/load | Two | Four | Eight |
| --- | ---: | ---: | ---: | ---: |
| 32 KiB | 2.9 | 1.6 | 0.8 | 0.3 |
| 1 MiB | 10.3 | 4.7 | 2.3 | 1.2 |
| 64 MiB | 166.8 | 99.2 | 47.4 | 15.8 |
| 1.276 GB | 213.5 | 102.1 | 52.6 | 31.0 |

A native pointer-chase test traversed randomized 64-byte nodes on guest CPU 7. Each point is the median of three timed 4,194,304-load trials after one warm-up pass. More independent chains expose parallel memory service. The chain experiment uses a different access pattern from Java admission. Its timings establish neither a latency floor nor the overlap achieved in the Java code.

Linux perf_event_open returned ENOENT for cycles, instructions, cache references, misses, branches and stalls on the actual Java owner thread. Hardware event values are unavailable. The archive includes the native probe, raw errors and software task-clock events. TSC ticks in the pointer chase are reference ticks. No IPC, cache-miss rate or bottleneck attribution is inferred.

| Profiled single owner | CPU ns/check | p50 ns | p99 ns | p99.9 ns |
| --- | ---: | ---: | ---: | ---: |
| Previous | 1,385 | 1,003 | 2,003 | 92,846 |
| Optimized | 1,041 | 860 | 1,577 | 60,523 |

The independent trials requested thread events after fill. Software event totals include per-window sorting. The CPU column includes virtual timestamps and probes and excludes sorting. Host interference varied. The interleaved comparisons are the primary evidence for relative speed.

Flight Recorder sampled Java execution during a separate full turnover every 2 ms. Before the change 37.7% of samples with a core frame mapped to the origin movement call site. In the final profile 42.0% mapped to the direct tag-store line and 31.7% to ordinary lookup dispatch. JIT inlining and sample locations can move attribution between lines. A store instruction cannot be assigned 42% of runtime from this evidence.

## 04   Memory and admission accuracy

| Configuration | Retained heap B | Direct B | Total B | B per identity |
| --- | ---: | ---: | ---: | ---: |
| Filled single owner | 1,064,912,936 | 210,005,952 | 1,274,918,888 | 12.749189 |
| Four owners with ingress | 1,064,879,720 | 210,005,952 | 1,274,885,672 | 12.748857 |

The single-owner result follows a 100M-debit fill with 105M ordinary slots. It includes the exact reserve. The second allocation includes four owner scratch areas and one producer with four 256-entry lanes. It repeated identically across three new JVMs. Removing the route arrays saves 820,352 bytes before array overhead. These deltas exclude JVM infrastructure, stacks and application buffers. Direct warm-up buffers make the memory columns of window and resident runs unsuitable for capacity claims.

The independent scalar turnover used 1,167 ns per check, p99 1,686 ns, with 1,022 reserve writes and no exhaustion, relocation or unauthorized grants in 3,906,250 probes. The difference from the 12.77-byte budget is about 2.08 MB over 100M identities. Treat the measured heap delta as JVM-specific. In the ten successive windows of 10M replacements the scalar p99 ranged from 1,406 to 2,062 ns. Window CPU costs ranged from 890 to 1,511 ns. No window met the target. A full local reserve can still deny eligible requests even when other regions have spare space.

## 05   Owner dispatch and competitive controls

| Same workers, seed 4 | CPU ns/check | p50 ns | p99 ns | p99.9 ns | Blocked |
| --- | ---: | ---: | ---: | ---: | ---: |
| Relocating PRIMARY | 1,045 | 869 | 2,296 | 58,502 | 3,906,172 |
| Optimized FIXED | 904 | 800 | 1,460 | 51,934 | 3,906,172 |

The direct comparison with relocating PRIMARY used both layouts from the updated branch, matching the paired protocol above. FIXED recorded -13.5% CPU and -36.4% p99. Both served all 100M eligible replacements. The independent controls below use separate JVMs and a different timing boundary.

| Independent turnover | CPU ns/check | p50 ns | p99 ns | p99.9 ns | Fresh refused |
| --- | ---: | ---: | ---: | ---: | ---: |
| Shared | 1,957 | 1,290 | 29,673 | 344,665 | 1,116 |
| Aligned | 1,098 | 813 | 1,675 | 64,885 | 1,124 |
| Relocating primary | 1,127 | 836 | 2,376 | 64,473 | 0 |
| Optimized fixed | 1,435 | 1,000 | 2,224 | 92,727 | 0 |

All four processes started at 100M. CPU includes each worker regenerating and filtering the input stream. The shared arm partitions requests by position. In that run and in ALIGNED some eligible replacements failed. Those failures reduce the number of duplicate probes. Individual calls are sampled after routing. Concurrent jobs may distort the independent rankings. FIXED was slower on CPU than ALIGNED and PRIMARY in this run.

| Full-table resident checks | CPU ns/check | p50 ns | p99 ns | p99.9 ns | Grants |
| --- | ---: | ---: | ---: | ---: | ---: |
| Uniform live | 779 | 683 | 1,175 | 54,713 | 0 |
| 90% hot | 402 | 263 | 1,026 | 24,525 | 0 |
| 4,096 hot | 269 | 226 | 410 | 999 | 0 |
| Single hot key | 82 | 82 | 159 | 217 | 0 |
| Eligible renewals | 976 | 722 | 1,304 | 62,091 | 4,000,000 |

Four million calls per row on the same 100M table. The first four rows check exact delays for denials. Only the renewal arm grants. Repeatedly denying one hot key does not establish a sub-200 ns fresh admission path.

| Fill only | Live identities | Permits granted | Heap B/offered identity | p50 ns | p99 ns |
| --- | ---: | ---: | ---: | ---: | ---: |
| Primitive · cold | 100,000,000 | 100,000,000 | 19.21 | 244 | 666 |
| Locked packed · cold | 100,000,000 | 100,000,000 | 12.73 | 809 | 1,529 |
| Release 1.0.0 · cold | 41,128,880 | 41,128,880 | 19.22 | 482 | 1,410 |
| Primitive · mixed | 100,000,000 | 112,500,000 | 19.21 | 290 | 753 |
| Locked packed · mixed | 100,000,000 | 112,500,000 | 14.74 | 846 | 1,850 |
| Release 1.0.0 · mixed | 97,123,141 | 104,266,034 | 19.22 | 705 | 1,585 |

Cold offers burst-one requests to 100M distinct keys. The mixed workload issues 112.5M requests at burst three. The primitive 120M-slot linear-probing reference lacks sustained reclamation. Release 1.0.0 has four rows of 20M cells and 65,536 hot slots and did not reach 100M live identities. The locked packed control uses 105M slots. The optimized owner path supports static burst one only. These fill samples measure the first request for a selected identity.

## 06   Read overlap and backpressure

| Read lead | CPU ns/check | p50 ns | p99 ns | p99.9 ns |
| --- | ---: | ---: | ---: | ---: |
| Off | 991 | 748 | 1,470 | 67,970 |
| 4 | 1,129 | 839 | 2,109 | 73,662 |
| 8 | 1,134 | 840 | 2,327 | 72,973 |
| 16 | 1,138 | 844 | 2,426 | 75,965 |
| 32 | 1,130 | 846 | 2,514 | 79,289 |

Five alternating arms saw 20M fresh requests each plus forbidden probes in one full turnover. CPU includes speculative reads. The latency clock runs from the current step to its callback. All tested positive leads raised p99. Keep the three-argument scalar drain as the default.

| Staged width | Hints CPU ns | Hints p99 ns | No hints CPU ns | No hints p99 ns |
| --- | ---: | ---: | ---: | ---: |
| 1 | 888 | 1,412 | 938 | 1,442 |
| 4 | 1,002 | 5,267 | 960 | 4,735 |
| 8 | 972 | 29,937 | 933 | 24,526 |
| 16 | 978 | 69,440 | 930 | 49,440 |
| 32 | 943 | 112,544 | 923 | 98,462 |

Staged p99 runs from the start of a ready window after the input copy to the selected callback. No division by width is applied. The no-hint arm removes speculative loads at compile time. Width one bypasses staging.

| Fresh offers/s | Delivered | Backpressured | Backpressure % | p50 µs | p99 µs | Scheduled p99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Unpaced | 221,185 | 778,815 | 77.88 | 489.80 | 6,523.82 | — |
| 250,000 | 998,707 | 1,293 | 0.13 | 1.48 | 894.61 | 1,641.55 |
| 1,000,000 | 987,965 | 12,035 | 1.20 | 1.39 | 556.62 | 6,084.69 |
| 4,000,000 | 797,053 | 202,947 | 20.29 | 189.02 | 1,104.36 | 4,481.98 |
| 250,000 | 997,980 | 2,020 | 0.20 | 1.50 | 673.74 | 2,470.65 |

A single producer submitted one million fresh arrivals and 15,625 probes per stage to four queues of 256 entries. The measured queue path uses optional lead eight. Time starts at the actual offer or its scheduled time and ends at callback entry. The producer retains responsibility for a backpressured request. Such requests have no latency sample. At one million per second, 12,035 fresh offers and 202 probes could not enter the queue. Of the delivered fresh offers, p99 took 557 µs from the actual offer and 6.085 ms from the schedule. Policy refusals, unsafe grants and queue backpressure are separate outcomes. A lower latency among delivered calls can coincide with a higher loss rate.

## 07   Verification and limitations

Lean 4.19.0 rebuilt the four proof modules with warnings as errors. The allowlist audit covered 224 theorems including eight new ones. The new lemmas establish exact lifting of time residues, FIFO origin advance, sweep safety, marker replacement and descriptor stability under disjoint updates. For unit cost U, the conservation bound is (executed + pending) × U + final capacity ≤ initial capacity + earned refill. Decoding preserves each live deadline under the window invariant. Advancing a certified FIFO floor leaves all live debts intact. A sweep may coalesce fully repaid rows. An exhausted reserve must reject the request. This applies to serialized, correctly routed transitions under one trusted monotonic time domain.

Z3 4.13.3 discharged 130 symbolic checks, including all 64 row alignments and preservation of the surrounding bits. TLC 2.19 passed 13 positive models and detected 38 intentional failures. The new projected marker model explored 15,197 distinct states with four identities, one ordinary slot and two reserve slots. The faults exercise sibling loss, missing marker reconstruction, stale authorization and overwrite on saturation. These results cover the models. Full refinement to Java bytecode, machine execution, durability, failover and availability remain outside the proof.

195 core and API tests passed. The suite includes an absolute-clock oracle, dense churn across many wraps, reserve sibling reuse, and bit-exact comparison against the generic encoder. Checkstyle passed for both changed Java files. Gradle 8.14.3 could not resolve plugin me.champeau.jmh 0.7.2. Compilation, JUnit, Checkstyle and JMH used standalone launchers. The entire JMH source set compiled. GitHub CI and a full Gradle build remain unverified.

The general limiter rerun included 52 smaller fills, 36 churn cases, 32 cost probes, 6 pressure traces, two 274-step routing traces, and three-fork JMH. The general traffic replay found no unsafe admissions in 35,337,600 offers with 1,177,645 conservative denials. The lane replay covered 144,820,800 offers. These tests exercise the general limiter separately from FIXED.

| Locked JMH · ns/op | 96K offered | 192K offered |
| --- | ---: | ---: |
| Previous | 259.5 ± 47.6 | 499.0 ± 47.7 |
| Updated | 278.2 ± 18.7 | 506.5 ± 102.1 |

| General ledger at peak | Workers | Fresh admitted | Returning admitted |
| --- | ---: | ---: | ---: |
| No grace | 1 | 58.29% | 2.03% |
| No grace | 4 | 57.64% | 32.40% |
| No grace | 8 | 56.39% | 90.95% |
| 25% grace | 1 | 56.20% | 99.88% |
| 25% grace | 4 | 56.20% | 99.99% |
| 25% grace | 8 | 56.20% | 100.00% |

The locked packed limiter at 112,000 slots shows why conservation alone is insufficient. Without grace, only 333 of 16,384 returning requests succeeded with one worker during the peak. Protecting returns for a quarter interval raised that to 16,364 at a cost to fresh grants. The experimental FIXED path has no equivalent grace policy.

The two JMH estimates overlap at each offered load once the reported error intervals are considered. No speedup is established for the general locked limiter. The measurements use Linux, a nine-vCPU Intel Xeon Platinum 8573C guest and OpenJDK 21.0.13.1, with assertions and Serial GC for owner trials. Earlier results from a different CPU are excluded from speedup calculations.

## 08   Decision

Keep the optimized fixed owner as an experiment. The storage budget and sampled conservation checks pass. Capacity pressure can still deny new identities, and bounded handoff can reject a request before the ledger sees it. The test does not establish a production SLO. The next measurement should collect the provided per-thread performance counters on a machine exposing the PMU, with isolated owner cores, independent placement seeds and multiple consecutive full turnovers. Determine whether the two home accesses or the dependent packed-row update is responsible for remaining stalls before changing the layout again.
