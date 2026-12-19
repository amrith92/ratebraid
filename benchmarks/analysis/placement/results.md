# Fixed placement at 100 million identities

Ratebraid  •  19 December 2026  •  Experimental branch  •  Four owners

Keep fixed placement available for evaluation. Leave read hints off. In the paired run, FIXED cost 1,020 ns of CPU per check and its p99 was 2,124 ns. That is -22.6% at p99 and -23.1% in CPU versus relocating PRIMARY. The ledger fits the memory budget. Fresh admissions miss the 200 ns goal.

## 01    Two full ledgers on the same workers

| Placement | CPU ns/check | p50 ns | p99 ns | p99.9 ns | Fresh refused | Unsafe probes |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| PRIMARY | 1,327 | 1,022 | 2,745 | 40,105 | 0 | 0 |
| FIXED | 1,020 | 832 | 2,124 | 34,173 | 0 | 0 |

Each instance started with 100,000,000 simultaneous debits and processed 100,000,000 fresh replacements. The same four owners alternated which table they served first each 10,000-key tick. Both saw identical keys, policy, salts, timestamps and 3,906,172 forbidden probes. A duplicate or next-tick early grant fails the run. CPU includes dispatch, callbacks, probes and sampling after routing. The percentiles cover 781,250 fresh checks per layout and include a minimal callback. Each ledger has its own storage. This design reduces timing drift but doubles the working set.

## 02    Independent full turnovers

| Layout | CPU ns/check | p50 ns | p99 ns | p99.9 ns | Fresh refused | Blocked probes |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Shared locked | 1,929 | 1,142 | 21,972 | 361,046 | 1,136 | 3,906,141 |
| Aligned | 1,033 | 741 | 1,694 | 34,936 | 1,124 | 3,906,134 |
| Primary | 1,787 | 1,032 | 2,775 | 98,214 | 0 | 3,906,172 |
| Fixed | 1,228 | 811 | 2,244 | 48,130 | 0 | 3,906,172 |

In separate processes FIXED cut p99 by 19.1% versus PRIMARY. ALIGNED was 550 ns faster at p99 and refused 11.24 eligible requests per million. No arm granted a forbidden probe. Each worker regenerated the entire tick and filtered for its owner. CPU here includes that overhead. SHARED instead divides by request position. Hardware scheduling, branch profiles, scope and co-running jobs make the two tables distinct experiments.

Four additional seeds at 5.12M identities each produced median run p99 of 2,660 ns for FIXED and 2,680 ns for PRIMARY. FIXED won two of four comparisons. Its run p99 ranged from 2,075 to 5,009 ns. Neither refused a fresh request. ALIGNED refused 284 in 20.48M. The timing evidence does not establish a stable p99 improvement across workloads.

## 03    Where the bytes go

| Measurement | Heap bytes | Direct bytes | Total bytes | B per identity |
| --- | ---: | ---: | ---: | ---: |
| One owner, filled | 1,065,734,176 | 210,005,952 | 1,275,740,128 | 12.75740 |
| Four owners and one ingress | 1,065,700,960 | 210,005,952 | 1,275,706,912 | 12.75707 |

The one-owner measurement follows a complete live fill. The second allocates all fixed arrays plus four 256-entry lanes before filling and repeated identically in three JVMs. Small baseline and class-loading differences obscure the cost of a few additional owners. Values are post-GC heap deltas plus direct buffer allocation per 100M identities. They exclude thread stacks, unrelated JVM memory, networking and application buffers. Warm-up objects in the window and resident harnesses distort their deltas. Neither is used for the memory claim.

At 105M ordinary slots across 64 stripes, each group has 32 rows. Six regional alternatives supplement two home groups. A reserve of 16 rows per 512 groups stores exact payloads and deadlines. The 103,424 reserve rows plus grouping counters consume 2,475,136 bytes before object headers. A full local reserve can still deny service even if another has room. An expired row is reusable. There is no eviction of unpaid debt.

The one-owner turnover admitted 100M, blocked 3,906,250 probes and recorded 1,132 reserve writes, zero relocations and zero reserve exhaustion. CPU averaged 1,387 ns with p99 of 1,924 ns. Across consecutive 10M-request windows p99 ranged from 1,734 to 2,084 ns. In the four-owner read experiments there were 1,124 reserve writes and no full reserve sets on insertion. Saturation and reuse were forced separately in Java tests.

## 04    Did early reads help?

| Lead | CPU ns/check | p50 ns | p99 ns | p99.9 ns | p99 change |
| --- | ---: | ---: | ---: | ---: | ---: |
| Off | 1,147 | 852 | 1,764 | 44,383 | +0.0% |
| 4 | 1,264 | 932 | 2,365 | 71,424 | +34.1% |
| 8 | 1,283 | 932 | 2,415 | 68,138 | +36.9% |
| 16 | 1,280 | 942 | 2,424 | 65,673 | +37.4% |
| 32 | 1,266 | 942 | 2,525 | 70,061 | +43.1% |

Each arm processed 20M fresh identities during a continuous rotation. For each current decision the owner reads two future headers at the indicated lead, then potential payloads halfway ahead. It never waits to fill a batch. All positive leads increased CPU and p99 versus no hints. These are speculative Java loads. Cache misses and realized hardware overlap were not directly measured.

| Ready width | Hints CPU ns | Hints p50 ns | Hints p99 ns | No hints CPU ns | No hints p99 ns |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1 | 1,589 | 872 | 1,943 | 1,735 | 1,974 |
| 4 | 1,761 | 2,675 | 24,035 | 1,829 | 8,777 |
| 8 | 1,813 | 4,949 | 44,474 | 1,818 | 41,367 |
| 16 | 1,784 | 9,498 | 130,023 | 1,919 | 117,570 |
| 32 | 1,762 | 18,735 | 287,669 | 1,750 | 228,999 |

The staged variant snapshots the ready window, warms the headers, reads candidate rows and commits in order. CPU includes array copies. Latency starts after the input copy at the start of the containing window and stops at that request’s callback. There is no division by window size. Width one bypasses staging. At width four the p99 penalty persists even with the speculative loads compiled out. Waiting behind other requests in a window and redundant reads make this a poor latency trade.

## 05    A hot denial is the only sub-200 ns result

| Resident traffic | CPU ns/check | p50 ns | p99 ns | p99.9 ns | Grants |
| --- | ---: | ---: | ---: | ---: | ---: |
| Random live | 748 | 671 | 1,162 | 30,307 | 0 |
| 90% hot | 539 | 431 | 1,082 | 18,685 | 0 |
| 4,096 hot | 361 | 281 | 892 | 1,412 | 0 |
| Single key | 115 | 70 | 101 | 280 | 0 |
| Renew eligible | 1,254 | 991 | 1,733 | 35,236 | 4,000,000 |

Four million calls per row after a 100M-identity fill. The first four scenarios check exact retry intervals on indebted identities. Renewal checks the first eligible timestamp for each of four million distinct identities. Only the last row performed successful callbacks.

## 06    Backpressure dominates end-to-end performance

| Offered/s | Dispatched | Queue full | Drop rate | p50 µs | p99 µs | Scheduled p99 µs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Unpaced | 53,011 | 946,989 | 94.70% | 1,491.49 | 12,164.61 | — |
| 250,000 | 990,576 | 9,424 | 0.94% | 1.58 | 2,635.48 | 2,902.50 |
| 1,000,000 | 906,685 | 93,315 | 9.33% | 1.92 | 1,798.02 | 70,813.36 |
| 4,000,000 | 610,950 | 389,050 | 38.91% | 380.67 | 963.37 | 982.10 |
| 250,000 | 946,734 | 53,266 | 5.33% | 2.11 | 5,886.76 | 10,923.97 |

A single producer offered one million fresh requests per stage and 15,625 early probes to four 256-entry lanes. Owners used lead eight when enough entries were published. The pacing clock is separate from virtual debt time. Queue-full offers receive no callback. Percentiles are conditional on successful enqueue. Scheduled latency includes producer lateness. Queue loss can make p99 look better under overload. At 1M/s, 93,315 fresh offers were dropped and scheduled p99 exceeded 70 ms. This shared guest was running other jobs. These numbers are a stress signal. Production capacity remains unknown.

## 07    Competitive controls

| Control | Live identities | Permits | Heap B/offered ID | p50 ns | p99 ns |
| --- | ---: | ---: | ---: | ---: | ---: |
| Primitive / cold | 100,000,000 | 100,000,000 | 19.21 | 420 | 1,002 |
| Locked packed / cold | 100,000,000 | 100,000,000 | 12.73 | 891 | 1,724 |
| Release 1.0.0 / cold | 41,128,651 | 41,128,651 | 19.22 | 912 | 2,425 |
| Primitive / mixed | 100,000,000 | 112,500,000 | 19.21 | 421 | 992 |
| Locked packed / mixed | 100,000,000 | 112,500,000 | 14.74 | 1,332 | 2,505 |
| Release 1.0.0 / mixed | 97,122,709 | 104,264,676 | 19.22 | 1,493 | 2,696 |

Cold offers 100M unique burst-one keys. Mixed allows a burst of three and sends two additional requests to every sixteenth key, totaling 112.5M permits. All controls saw 100M unique identities. Release 1.0.0 did not retain 100M indebted identities. Per-offered-key memory understates its cost per accepted identity. The primitive table is a 120M-slot linear-probing reference without rolling reclamation. Release uses four rows of 20M cells and 65,536 hot slots. Locked packed uses 105M slots. FIXED only supports the burst-one experiment. These fill percentiles sample the first request for each selected key. They cannot be compared directly to replacement latency.

The general limiter rerun included 52 smaller fills, 36 contention cases, 32 cost probes, two 274-step routing traces, six pressure cases and three-fork JMH. At 112K slots, JMH reported 376 ± 258 and 538 ± 251 ns/op for 96K and 192K offers per virtual period. The prior build gave 217 ± 23 and 597 ± 467 ns/op. Wide intervals preclude a speed claim. The general traffic replay recorded 1,177,645 conservative denials and zero unsafe admissions across 35,337,600 offers. The separate lane replay covered 144,820,800 offers. Neither exercises the new owner API.

## 08    What is verified

Lean 4.19.0 rebuilt all four modules with warnings as errors. The axiom audit covered 216 theorems including nine new placement and prefetch lemmas. Placement preserves live deadlines when the key is paid and the slot is free. Advancing or rebasing time preserves the representation. Erasing speculative read steps leaves a legal ordered delivery trace. Executed and pending callback credits plus remaining capacity cannot exceed initial capacity plus earned refill.

TLC 2.19 completed 12 positive models and found 34 expected counterexamples. The new model explored 15,197 distinct states over four keys, one ordinary row, two reserve rows and a two-key window. All four new faults were detected. The models assume correct serialization, identity mapping and exhaustive membership checks. They do not verify JVM execution, arbitrary clock sources, availability, crash recovery or lossless queue delivery.

All 191 core and API tests passed on OpenJDK 21.0.13.1 with Java 17 source and target. Checkstyle passed on the experiment’s library, tests and JMH changes. The Gradle distribution could not be downloaded. Validation used direct Java compiler and JUnit launches. No full Gradle build or GitHub CI pass is claimed.

## 09    Decision

Retain the exact reserve as an option. Keep speculative reads disabled by default. Do not enable this queue for latency-sensitive traffic based on these measurements. A useful next experiment is to instrument actual cache misses and memory stalls on dedicated, pinned hardware, with fixed salts across multiple full turnovers and offered-load latency that includes queue drops. Test recovery through several periods of concentrated reserve exhaustion before considering deployment.

Linux guest, nine virtual CPUs, AMD EPYC 7763, Serial GC, assertions enabled for the large owner trials. Virtual daily period 86,400,552,963,539 ns. The fixed-point policy and a single full turnover do not model all production traffic. Shared host load varied across runs. Results are observations from this environment.
