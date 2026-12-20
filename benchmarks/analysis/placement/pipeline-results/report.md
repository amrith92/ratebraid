# Early FIFO reads and colocated payloads at 100M identities

**Keep WORDS.** The isolated repeat raised owner CPU from 928 to 1,011 ns per call and p99 from 3,167 to 3,809 ns. PIPELINED meets the memory and correctness criteria. The measured churn costs remain well above 200 ns. The strongest result is a reduction in redundant successor reads by delaying speculation until the primary selection is settled. The end-to-end value of that change remains uncertain.

[Storage and verification changes](https://github.com/amrith92/ratebraid/commit/de8ad3180e0934420e225d86b9c6349f159c7b4d) · [Layout and owner contract](../../../../docs/FIXED_PLACEMENT.md) · [Rerun instructions](../README.md)

## What changed

The previous writer read the successor when publishing the new FIFO head. PIPELINED starts the load for each provisional full ordered winner, then finishes route checks. A later route can still deny a request or renew an existing row. A later candidate can replace the first choice. Only an eligible insertion reuses the saved successor. A slide, sweep or renewal forces a fresh load if a new head is needed.

The independent 64-bit and 16-bit fields now occupy one aligned payload buffer per stripe. Twenty-six pairs in each 32-slot group fit within one cache line. Six pairs span two lines. All individual fields are naturally aligned and disjoint. The 64-byte group header is still shared and each stripe requires one stable owner.

## Memory

| Configuration | Heap B | Direct B | Total B | B per identity |
| --- | ---: | ---: | ---: | ---: |
| [Prior WORDS allocation](../word-results/footprint-1.csv) | 1,051,755,720 | 210,005,952 | 1,261,761,672 | 12.617617 |
| PIPELINED allocation, four owners | 1,768,512 | 1,260,019,584 | 1,261,788,096 | 12.617881 |
| PIPELINED after scalar fill | 1,802,392 | 1,260,019,584 | 1,261,821,976 | 12.618220 |

Three fresh four-owner allocations with a 1,024-slot ingress queue gave the same result. The ledger reserves all 105M ordinary slots and the exact overflow reserve up front. These deltas measure retained JVM heap and direct memory attributable to allocation, including alignment padding. They exclude the rest of the service and process RSS. The filled scalar ledger leaves 15,178,024 B under the 1,277,000,000 B budget. Plan for about 1.26 GB of direct memory plus headroom. The resident driver releases warm-up storage around its baseline and reported a negative heap delta. Exclude that estimate and the instrumented runs from memory sizing.

## Matched churn

Each comparison keeps the original e5cc2e1 WORDS classes and PIPELINED live in one JVM. Four owners receive identical pre-routed sequences, clocks and salts. Service order alternates after every tick of 10,000 fresh keys. The seeds reverse the initial arm order. After 100M live debits, each arm processes 100M fresh replacements, 3,906,172 duplicate or premature probes and 781,250 sampled fresh dispatches. CPU is summed owner thread time per call including probes, loop checks and minimal callbacks. Wall percentiles cover fresh dispatches. Routing into the owner and queueing are outside this measurement.

| Trial | Layout | CPU ns/call | p50 ns | p99 ns | p99.9 ns |
| --- | --- | ---: | ---: | ---: | ---: |
| 4 | WORDS | 1,147.2 | 907 | 3,115 | 70,665 |
| 4 | PIPELINED | 1,248.7 | 925 | 3,516 | 71,216 |
| 17 | WORDS | 3,479.4 | 1,225 | 22,355 | 157,906 |
| 17 | PIPELINED | 1,754.7 | 1,057 | 11,257 | 92,318 |
| 17 repeat | WORDS | 927.7 | 798 | 3,167 | 50,831 |
| 17 repeat | PIPELINED | 1,010.6 | 798 | 3,809 | 56,551 |

Trial 4 increased CPU 8.8% and p99 12.9%. Trial 17 reduced both by about 50%, while both arms had markedly higher tails. Those trials overlapped other benchmark and verification processes. Their disagreement prompted a repeat with the same seed, CPU set, harness and service order after all other work completed.
On the [isolated repeat](isolated/pair-17.csv), CPU rose 8.9% and fresh p99 rose 20.3%. The repeat ran alone among our benchmark and verification jobs on guest CPUs 4–8. This does not guarantee exclusive physical cores. Keep all three observations separate. The results do not support a general claim of lower p99. Each arm admitted 300M fresh replacements and rejected all 11,718,516 forbidden probes in aggregate. The repeated seed replays the same identities. The live population was 100M at a time.

## Which changes paid off?

All six uninstrumented scalar JVMs began and ended with 100M live debits, admitted all 100M new requests and blocked all 3,906,250 probes. There were no relocations or full-reserve events. Same seed and fixed-point daily policy throughout. The control here uses the current source with layout WORDS. Host pressure varied and processes shared the guest. The rows are single observations and cannot establish a ranking.

| Build | CPU ns/call | p50 ns | p99 ns | p99.9 ns |
| --- | ---: | ---: | ---: | ---: |
| WORDS | 1,007.5 | 823 | 1,471 | 63,910 |
| Early read only | 1,457.4 | 999 | 2,106 | 108,095 |
| Colocation only | 1,073.0 | 835 | 1,634 | 53,937 |
| PIPELINED | 1,137.1 | 875 | 1,709 | 83,348 |
| Centered fields | 1,246.3 | 855 | 1,818 | 83,363 |
| Guarded read | 1,082.2 | 751 | 1,439 | 77,668 |

The centered experiment replaces offset tables with arithmetic. Each 40-byte block stores two longs, four shorts and two longs. This preserves the 26 colocated pairs per 32 slots. It did not yield a convincing speedup. The guarded build waits until both primary homes have been checked and issues the read only for a primary winner when the route summary is nonempty and a slide is unnecessary. Both are temporary benchmark builds.

## Why eager reads can lose

The instrumented scalar replays reset counters after filling the ledger. Instrumentation changes generated code, so their timings are excluded. Both builds made 265,964,487 route membership checks, performed 99,998,978 ordinary writes and updated the FIFO head cache 97,918,103 times. Of those writes, 80,345,798 had both fields on one line. Those are logical address relationships. Hardware traffic depends on cache state.

| Turnover counter | Eager | Guarded |
| --- | ---: | ---: |
| Early successor reads | 123,597,264 | 59,222,980 |
| Reused at publication | 88,558,542 | 59,222,935 |
| Reused with a later membership check | 65,010,488 | 42,823,127 |
| Unused | 35,038,722 | 45 |
| All successor reads for cache publication | 132,956,825 | 97,918,148 |

Total reads equal early reads plus cache updates minus reused reads. The eager path did 35.8% more successor reads than fetching only at publication. A provisional winner can lose, a late hit can bypass the insertion, and a clock slide can force a reload. The guard eliminates nearly all redundant reads but shortens the interval available to overlap work. A nonempty route summary can describe a different choice and lead to no further membership check. Only 42.82M guarded reads were reused after another such check. Source order alone does not establish physical overlap.

Instructive 0.1.7 recorded 11,681 CPU samples during another turnover. Two C2 compilations of Local.two received 6,607 samples. At offsets 0x9cf and 0x9d3 in compilation 1018 and 0xb09 and 0xb0d in compilation 912, 5,535 samples (47.4%) landed on an indexed load or the following test. The first listing then stores the loaded value in the plan. This is consistent with moving work into route selection. Each requested hardware performance event was unavailable, so cache misses and stall cycles remain unmeasured. See [sampled offsets](instructions.csv).

## Resident traffic and ingress

The single-owner driver prefilled 100M debtors and checked 4M decisions for each pattern. It verified the exact retry of every denial and the success of all due renewals. Only repeated denial of one key achieved sub-200 ns average CPU.

| Traffic | CPU ns/call | p50 ns | p99 ns |
| --- | ---: | ---: | ---: |
| Uniform denial | 1,099.9 | 690 | 1,371 |
| 90% from 4,096 hot keys | 550.4 | 308 | 1,102 |
| 4,096 hot keys | 387.7 | 280 | 479 |
| One hot key | 167.4 | 112 | 223 |
| Due renewals | 1,296.8 | 763 | 1,973 |

The ingress replay ran alone on the nine guest CPUs. It began with 100M live identities. One producer fed four owners through 256-slot queues with lookahead eight. It attempted one million fresh requests per stage plus forbidden probes. A full queue rejects a request before admission. All 4,351,465 delivered fresh requests were granted and all 67,630 delivered probes were denied. Another 10,495 probes never entered the queue. The offered rates are scheduling targets. Callback percentiles exclude queue rejections.

| Target fresh/s | Delivered | Queue rejected | Offer to callback p99 | Schedule to callback p99 |
| --- | ---: | ---: | ---: | ---: |
| Unpaced burst | 479,547 | 520,453 | 2.259 ms | 195.368 ms |
| 250K | 990,850 | 9,150 | 2.391 ms | 3.291 ms |
| 1M | 985,449 | 14,551 | 0.909 ms | 1.789 ms |
| 4M | 919,731 | 80,269 | 0.465 ms | 31.091 ms |
| 250K recovery | 975,888 | 24,112 | 1.994 ms | 3.603 ms |

At 4M/s the producer fell behind its schedule. Measuring from the eventual offer understates delay. For the unpaced burst, all requests have the same planned start. The 250K recovery stage still lost 2.41% of fresh offers. These queue and scheduling costs rule out a production latency claim.

## Verification limits

- All 200 core and API JUnit tests passed in the standalone runner. Checkstyle passed on the five changed Java files. The tests compare exact deadlines and storage contents against FIXED through saturation, turnover, translation and reset. Other cases exercise later hits, sweeps, wraparound and all 640 byte positions in two groups. The centered build also passed the five word tests. Guarded passed the differential and address tests.
- Lean 4.19 checked 237 theorem audits across four modules. The six new lemmas cover successor separation, sweep reload, hit bypass, snapshot reuse, conservation with head correspondence and group separation. They compose with paid-debt, expired-victim and single-owner assumptions.
- Z3 4.13.3 discharged 326 bit-vector checks. The harness also read the Java offset tables and exhaustively checked disjoint aligned coverage of all 320 bytes.
- TLC completed 14 valid models/configurations and detected the expected invariant violation in 42 fault configurations. Pipeline checked 51,280 distinct states with two groups of two rows and four keys. Mutations covered the wrong winning group, stale post-sweep state, an aliased write and skipping later verification. The local run used a 300 MiB TLC heap.
- These are model-level proofs and implementation tests. They do not establish an end-to-end JVM refinement, crash recovery, arbitrary concurrent mutation safety or production latency.

The guest exposed nine CPUs on Linux x86-64, Xeon Platinum 8573C, OpenJDK 21.0.13.1 with Serial GC. The benchmark uses synthetic input, a stable owner per stripe, 64 stripes and a static single-token period of 86,400,552,963,539 ns. There is no support here for process migration or arbitrary quota policies.
