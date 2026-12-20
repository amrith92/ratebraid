# Three-request admission at 100M live identities

**Keep scalar WORDS for latency-sensitive traffic.** The [specialized implementation](https://github.com/amrith92/ratebraid/commit/75d444201c743c336a6008dad99a19fb56ecd2fd) is opt-in. It fits 12.77 B per live identity and improves on the general width-three staging API. It misses the 200 ns target and loses to scalar on direct p99 in both matched runs. Seed 17, measured after validation finished, cost 856 ns per check, about 4.28 times the target. Its p99 was 3.537 µs versus 1.471 µs for scalar.

All **407,812,344** result comparisons matched across two fills and turnovers. Per arm, the measured turnovers granted all 200M fresh requests and denied all 7,812,344 probes. The measured owner loops allocated zero heap bytes. The modest CPU gain on seed 4 disappeared on seed 17. Request completion still includes the work ahead of a later member of a triple. The queue delivered more traffic at the paced 4M/s point and less in the unpaced burst. Those observations do not justify a default change.

## Two full matched replays

Each JVM holds two independent WORDS ledgers. Each has 105M ordinary slots, 64 stripes and four owners. The two arms use the same request stream and placement salts. One synthetic period fills 100M simultaneous live debts. The next replaces 100M identities and probes 3,906,172 immediate duplicates or identities one tick before expiry. The owner processes the same block on each ledger and alternates their order. The code checks retry arrays after each block, including the initial fill. A wrong grant, incorrect fresh denial or unequal delay aborts the run.

Timing covers turnover only. Owner CPU sums the four owner thread clocks and divides by all requests including probes. It includes decision work, mutations, minimal callbacks, sampling and loop overhead. Routing into each owner's array, barriers and result comparisons are outside the timer. Each latency sample starts immediately before a ready scalar call or a ready triple and ends inside that fresh request's callback. This captures time spent behind earlier members of a triple. It excludes upstream queueing and any time to accumulate requests. Each pair samples the same fresh IDs. Do not interpret reciprocal aggregate throughput as service latency.

| Seed | Path | CPU ns/check | p50 µs | p99 µs | p99.9 µs | Timed heap bytes |
|---:|---|---:|---:|---:|---:|---:|
| [4](match-4.csv) | scalar | 1,399 | 0.935 | 2.785 | 70.715 | 0 |
| [4](match-4.csv) | three | 1,316 | 1.772 | 5.363 | 123.765 | 0 |
| [17](match-17.csv) | scalar | 848 | 0.814 | 1.471 | 29.111 | 0 |
| [17](match-17.csv) | three | 856 | 1.559 | 3.537 | 66.205 | 0 |

Seed [4](depth-4.csv) had 77.07% of measured calls in triples with distinct stripes. The three-way CPU change was -5.9% and the p99 ratio was 1.93× scalar. Both arms sampled 781,287 fresh requests.

Seed [17](depth-17.csv) had 77.06% of measured calls in triples with distinct stripes. The three-way CPU change was +0.9% and the p99 ratio was 2.40× scalar. Both arms sampled 781,365 fresh requests.

The distinct-stripe count is reconstructed from the trace. It is an upper bound on descriptor reuse. Partial tails, stripe collisions, marked homes, clock translation and invalidation are all eligible for scalar handling. The timed heap deltas use the owner thread allocation counters and exclude setup and the benchmark’s postprocessing.

## One ledger under continuous churn

The [rotating comparison](cycle-17.csv) primed all paths, then shared a single turnover among them in rotating blocks. Each arm received about 33.33M fresh identities. The three paths used the same ledger but different requests. All 100M fresh replacements were admitted and 3,906,172 probes were denied. There were 1,110 reserve writes, zero reserve exhaustion and zero relocations. This trace does not establish behavior under sustained overflow saturation.

| Path | CPU ns/check | p50 µs | p99 µs | p99.9 µs |
|---|---:|---:|---:|---:|
| Scalar | 1,001 | 0.804 | 1.515 | 54.420 |
| General staging, width 3 | 1,192 | 2.398 | 11.655 | 149.847 |
| Specialized three | 984 | 1.607 | 3.838 | 100.094 |

Specialization reduced CPU by 17.5% and p99 by 67.1% compared with the general staging API at the same width. Against scalar the CPU difference was only 1.7% and p99 was 2.53 times as high. The general API requires copying ready array slices to index zero. Those copies are included in CPU but precede the latency timer. The new offset API reads the same source arrays directly. Comparing whole APIs cannot isolate the benefit of the six early loads.

## Bounded ingress

A single producer offers one million fresh keys plus 15,625 probes in each phase to four 256-entry queues after priming 100M identities. Each owner drains up to 64 entries per call. The scalar control uses plain drain with no hints. Each row reports fresh grants and p99 for delivered fresh requests. Offer latency begins just before the enqueue attempt. Scheduled latency includes producer lateness. Unpaced input has no scheduled latency. The harness checks delivery counts and asserts that every delivered forbidden probe is denied.

| Fresh offers/s | Scalar grants | Three grants | Scalar offer p99 ms | Three offer p99 ms | Scalar scheduled p99 ms | Three scheduled p99 ms |
|---|---:|---:|---:|---:|---:|---:|
| Unpaced | 324,350 | 169,611 | 2.854 | 2.494 | — | — |
| 250k | 979,948 | 981,647 | 4.589 | 0.922 | 4.813 | 5.243 |
| 1M | 698,037 | 887,510 | 8.033 | 1.360 | 11.470 | 2.545 |
| 4M | 599,297 | 964,927 | 4.385 | 0.449 | 4.389 | 1.945 |
| 250k recovery | 990,311 | 990,142 | 3.929 | 0.559 | 3.945 | 6.711 |

The [scalar](queue-scalar.csv) and [three-way](queue-three.csv) runs granted every delivered fresh request, and neither granted a forbidden probe. Every missing fresh grant was queue backpressure. At the nominal 4M/s stage, the three-way run delivered 964,927 fresh grants, with 35,073 offers turned away and 546 probes dropped before admission. The scalar run delivered 599,297 grants, turned away 400,703 offers and dropped 6,320 probes. Scheduled p99 at this point was 1.945 ms versus 4.389 ms. At 250k/s recovery three-way delivered 169 fewer fresh grants. In the unpaced burst it delivered only 169,611 versus 324,350 for scalar.

These are separate JVMs and short phases, with substantial scheduling variability. The first phase is unpaced. Phase-specific arrival bursts and earlier drops change the requests and live debt in later phases. Even at 250k/s both queues lost requests. The higher delivery observed at 4M/s deserves a paced, interleaved repeat on dedicated hardware before any production capacity claim. Use the matched replay for service comparisons under continuous churn.

## How the path works

The [new API](../../../../docs/FIXED_PLACEMENT.md#three-ready-requests) accepts three ready requests for one owner. It keeps the keys, times, request IDs and six home descriptors in local variables. The Java compiler decides how many occupy registers. The first decision proceeds immediately after those reads. Verification of candidate tags, exact payloads, FIFO replacements and clock advancement happen only for the current request. The owner writes each retry and dispatches the callback in order. Earlier callbacks can change later decisions.

If any two stripes coincide, all three requests use scalar lookup. The same applies to layouts other than WORDS and FIXED. A touched stripe, a marked reserve or proximity to global clock translation makes the owner reload the affected request. A scalar callback on another stripe leaves the pair usable. All decisions use the existing scalar commit logic, including exact reserve insertion on local exhaustion. The queue processes a short tail immediately. A throwing callback consumes just its own decision and all earlier decisions. It leaves the remaining queue entries and their quota untouched.

The earlier read-only experiment used an unchanged population and projected half a period of refill per fresh probe. It did not write the ledger, handle overflow or deliver callbacks. Its gains cannot be projected onto sustained turnover. No hardware event counters were collected in this test.

## Storage and allocation

Three separate allocations ([one](footprint-1.csv), [two](footprint-2.csv), [three](footprint-3.csv)) each measured 1,051,763,224 heap and 210,005,952 direct bytes. The total of 1,261,769,176 bytes is **12.61769176 B per live identity**, including the reserve, per-owner scratch and four 256-entry queues. This matches the [preceding allocation](../staged-results/footprint-1.csv). The remaining margin at 100M is 15,230,824 bytes. This is a retained storage estimate for one ledger, excluding JVM infrastructure, application state, owner stacks and benchmark inputs. The rotating trial also records a warmup-dependent diagnostic delta without queues. Use the dedicated allocation controls for the budget.

## What is verified

For an identity, let U be a unit debit, p pending executions, d dispatched executions, and C the remaining credit. The new [Lean proof](../../../../formal/lean/Packed.lean) establishes the following bound for every modeled prefix, including an abandoned suffix.

$$
(p+d)U + C_{end} \le C_{start} + (earned_{end}-earned_{start}).
$$

An observation remains valid across disjoint writes. An intervening write to its stripe clears validity. The proof establishes the pre-translation guard, equality of the chosen pair to a fresh read when it may be reused, and equality of the result including retry. It then maps any trace of checked commits, scalar steps and callbacks to the existing delivery invariant. The assumptions are an accurate read, invalidation before mutation, unchanged descriptors on ordinary clock advance, a valid scalar transition and a full unit charge on a zero delay. The proof models the projected identity and assumes exclusive ownership. It does not derive these premises from JVM bytecode.

- Lean 4.19 built with warnings treated as errors. The kernel axiom audit covered 247 theorems across four modules, including five new theorems.
- [TLC](../../../../formal/tla/Three.tla) explored 2,278 distinct states for the new model. It includes three positions, four keys on three stripes, reserve debt, logical rebase, callback interference and early termination. It detected all five injected faults covering collisions, early release, invalidation, reserve and translation. All 16 valid configurations passed across the suite and 50 intentional faults failed as expected. TLC used two workers and a 300 MiB Java heap.
- [Z3](../../../../formal/check-packed-bits.py) passed 530 non-vacuous checks, including signed clock bounds, the invalidation sentinel, owner masks and distinct ring slots. The standalone JUnit run passed 212 core and API tests. The [new cases](../../../../core/src/test/java/io/ratebraid/core/ThreeAdmissionTest.java) cover saturated reserve, recovery, duplicate keys, offset and alias behavior, nested calls, throws, rebasing and wraparound. Checkstyle passed on the changed Java library and unit test sources.

These checks do not prove production latency, failover safety, arbitrary concurrent writes or the complete Java memory model. The workload uses synthetic identities, deterministic salts and one daily burst-one policy. No production traffic was replayed.

## Reproduction

Follow [Three ready requests](../README.md#three-ready-requests) using the placement driver. Measurements used OpenJDK 21.0.13.1, Serial GC, assertions and a virtualized Xeon Platinum 8573C. CPU affinity was 4–8 for owner runs and 0–8 for ingress. Threads could migrate inside those sets. Validation processes shared the machine during the first pair and part of the single-ledger run. Seed 17 of the matched pair ran after those checks. Separate processes do not guarantee physical CPU isolation.
