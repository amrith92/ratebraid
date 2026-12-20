# Fewer payload lines at 100M live identities

**Keep [BLOCKED](https://github.com/amrith92/ratebraid/commit/7a64e6dc709b9692ef9cc164e2c19b7ef9d1a395) opt-in.** It fits 12.77 B per identity, matches every scalar WORDS decision and improves p99 on both seeds. It misses 200 ns by a wide margin. The faster trial still required 2,175 ns of owner CPU per check. The direction of the change is encouraging. Two runs on a shared VM do not establish a reliable effect size.

| Seed | Scalar layout | CPU ns/check | Grant p50 ns | Grant p99 ns | Grant p99.9 ns | Grant samples |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| [4](match-4.csv) | WORDS | 3,332 | 1,078 | 2,702 | 580,511 | 781,287 |
| 4 | BLOCKED | 2,742 | 961 | 2,152 | 360,426 | 781,287 |
| [17](match-17.csv) | WORDS | 2,257 | 1,142 | 3,928 | 201,876 | 781,365 |
| 17 | BLOCKED | 2,175 | 1,092 | 3,702 | 178,608 | 781,365 |

Owner CPU fell 17.7% and 3.6%. Grant p99 fell 20.4% and 5.8%. All 407,812,344 paired decisions and retry delays matched, including both fills. Across the two turnovers each layout admitted all 200M fresh requests and denied all 7,812,344 forbidden probes. Thread allocation counters recorded zero bytes in the timed owner loops.

Guest CPU steal time during the two turnovers was approximately 36.6% and 26.8% across the allowed CPUs. The large changes in the control and extreme p99.9 values make these measurements unsuitable for production sizing. Per-seed comparisons are more useful than historical absolute times. The JVM, pre-routed synthetic inputs, two co-resident ledgers and scheduler can all affect the result. No time has been removed from the measurements to compensate.

**Next decision.** Keep scalar WORDS as a control. Repeat on an isolated machine with hardware counters and compare complete admissions, including queue delay. If the line savings persist, prioritize avoiding a second home read only when an exact, reclaimable indicator proves the key absent from all alternate locations and a primary slot is eligible. Such a change would also need to preserve placement capacity, retry behavior and the memory ceiling. A missing tag in just one home cannot authorize a grant.

## Paired measurement

Each [trial](../bench/BlockMatch.java) starts two empty 105M-slot ledgers with identical salts and one daily burst-one policy. Four owners service 64 stripes. The fill supplies 100M distinct identities in 10,000 ticks. Over the next 10,000 ticks, 10,000 old debts mature at each tick and 10,000 distinct new identities replace them. Thus the ledger holds 100M live debts at each completed tick. Each turnover includes 3,125,000 immediate duplicates and 781,172 early probes of identities due in the next tick. This is a continuously turning synthetic population with synchronous expiration batches. It does not model skewed production traffic, external queueing or process failure.

Requests are pre-routed. The two arms alternate execution order on each tick. Every retry delay is compared outside the timed region. CPU uses thread time divided by 103,906,172 checks per arm per turnover, including denials, callbacks, sampling and result stores. It excludes key generation, owner routing and comparison. Wall-time samples cover fresh dispatch to entry into the grant callback. Tail percentiles are per sampled request, with one candidate every 128 positions and probes skipped. All timings include JVM and guest scheduling effects. CPU per check and elapsed latency per successful request answer different questions.

The host exposed an Intel Xeon Platinum 8573C, Linux x86-64, OpenJDK 21.0.13.1, Serial GC, assertions enabled, a 4,100 MiB maximum heap and CPUs 4–8 for timed work. The first run overlapped other validation on separate guest CPUs. The second fill overlapped the Lean axiom audit, which finished before measured turnover. Hardware performance counters were unavailable. The Linux perf event probe returned ENOENT for all ten hardware configurations and accepted the software task clock. Neither run establishes a capacity or latency guarantee on dedicated hardware.

## Footprint and batch compatibility

Three fresh JVMs each measured **1,261,793,600 bytes**, including 1,774,016 bytes of retained heap delta after GC and 1,260,019,584 bytes of direct buffer pool growth. That is **12.617936 B per live identity** and 15,206,400 bytes below the cap. The denominator is 100M live identities. The numerator includes 105M ordinary slots, aligned padding, routing, reserves, scratch and a four-owner queue with 1,024 slots. It excludes input generation, JVM overhead, the owner threads and the other benchmark arm. This measures retained ledger memory, not process RSS. Direct memory must be provisioned separately.

The [batch check](../bench/BlockWindows.java) uses both supported batch APIs at the full geometry with traffic concentrated on three stripes. A 1M-slot fixture would fail the 43-bit suffix precondition. Across 8,774,872 comparisons, every retry matched scalar WORDS, including 1,280,054 denials, 4,848 reserve writes, 908,546 full-reserve events and 1,857,895 grants after a two-period idle gap. These are correctness results. The timed comparison uses only scalar calls.

## Where a grant spends its memory accesses

One scalar replay follows every request for stripe zero of seed 4 from empty through turnover. The global clock and the positions of duplicate and early probes are unchanged. The [probe](../profile/BlockProbe.java) measures distinct logical 64-byte header and ordinary payload lines per decision in a separate generated build. Read and write to the same line count once. Reserve arrays, plan objects, thread state, input buffers, TLB activity and cache residency are outside the count. The figures describe addresses, not measured cache misses.

| Address model | Payload lines / grant | Header + payload / grant | Payload lines / denial |
| --- | ---: | ---: | ---: |
| WORDS, eight assumed offsets | 2.146–2.185 | 4.815–4.853 | 2.010–2.013 |
| Previous aligned offsets | 1.321 | 3.989 | 1.213 |
| BLOCKED | 1.257 | 3.925 | 1.099 |

The trace includes 1,562,427 grants and 61,257 denials. The WORDS estimates map each access to disjoint short and long arrays with a common assumed starting offset of 0, 8, …, 56 bytes. Actual heap placement may differ. Previous aligned offsets model the earlier payload locations on the same scalar access sequence, excluding speculative reads. Only BLOCKED is executed in this trace. The timed trials execute the real WORDS and BLOCKED implementations.

Of 1,562,414 ordinary writes, 1,489,700 fit in one payload line and 72,714 touch three. Of 1,530,710 FIFO advances, 1,276,241 (83.38%) read the new cached deadline from the same line as the complete write. Considering **all** verification, FIFO and replacement accesses, 79.76% of grants touch exactly one payload line, up from 68.75% under the previous aligned offsets. Two rows out of 32 must still be split for this five-line geometry because each complete ten-byte row consumes one of at most six places on a line. The average hides an expensive split path.

The common header work still averages 2.668 lines per grant. Moving from separate WORDS arrays to BLOCKED cuts the counted total by 18.5–19.1%. Moving from the previous aligned offsets saves only 1.61%. An exact hit must still validate the remaining identity bits. A deadline in the same coarse time bucket still needs exact comparison. Either home can have a matching resident or a route to an alternate. Co-locating payload fields cannot prove absence in the second home.

## What was checked

- [Lean](../../../../formal/lean/Packed.lean) proves bounds, pairwise disjointness of all 160 halfword positions in each group, and one-line placement for the first 30 rows. The replacement theorem assumes the live-debt relation, a paid incoming identity and an eligible victim after exact deadline refinement. It preserves the relation for every live debit and shows that the next row's high deadline bits survive placement, including wraparound.
- [Bit vectors](../../../../formal/check-packed-bits.py) cover the rotation, inverse, cache publication, aligned addresses and preservation of the 17 high identity bits on clock translation. The 601 checks include 71 new ones. The model uses the same stripe bound as the implementation.
- The existing [Pipeline model](../../../../formal/tla/Pipeline.tla) explored 51,280 distinct states. All four negative controls produced the intended ExactHead or Conservation violations. This is a focused rerun of the FIFO protocol. It abstracts away physical offsets.
- Java tests cover all bytes of two consecutive groups, one-bit and random round trips, and comparisons with the packed oracle during pressure, reuse and time translation. The proof applies to the mathematical transition and encoding. JVM execution, the Java memory model and unbounded production traces remain outside the proof.

The Lean axiom audit passed for 252 theorems across four modules, including five new ones. All 214 Java tests passed. See [reproduction instructions](../README.md), [address counts](lines.csv), [batch results](windows.csv) and [one of three identical footprint trials](footprint-1.csv).
