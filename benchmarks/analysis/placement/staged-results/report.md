# Staging independent owner requests at 100M live identities

**Keep scalar WORDS.** The ordered pipeline preserved quota decisions and fit the memory budget. It missed the 200 ns owner CPU target and made callbacks much slower than scalar. It is available as an opt-in experiment in [OwnedAdmission](../../../../core/src/main/java/io/ratebraid/core/OwnedAdmission.java) and [OwnerDispatch](../../../../core/src/main/java/io/ratebraid/core/OwnerDispatch.java).

The apparent CPU win in the three-ledger replay reversed on both single-ledger sweeps. Scalar won every width comparison in both sweeps. Even the fastest staged result, 918 ns at width 32, needed 4.6 times the target and delivered 116 µs p99. There is no evidence here for promoting a window size to a production default.

## What changed

The previous [single-request experiment](../pipeline-results/report.md) read a possible FIFO successor before the winning route was known. The new path uses WORDS. It builds FIFO links within each owner window, reads both home descriptors for each independent stripe, then computes the corresponding decisions. It reads a successor payload only after identifying an eligible winning replacement. It orders publication and callbacks by request position. No caller waits for a window to fill.

The [width-eight trace](depth.csv) contained 13,005,745 windows with 82,080,254 initial stripe heads. That is 6.31 independent heads per window, with 21,825,918 calls behind a prior request on the same stripe. Only 9.52% had eight independent heads. These are scheduling opportunities. They do not measure simultaneous hardware misses. Even a first-position callback waits for validation, descriptor reads and planning across the group. A pending callback can also stall every later completion.

## Matched 100M replay

Four owner threads serve 64 stripes under a daily burst-one policy. Each of three ledgers has 105M ordinary slots. Each fills 100M identities, admits 100M replacements over one simulated period and denies 3,906,172 probes during turnover. The probes include immediate duplicates and attempts against identities one tick before expiry. The synthetic clock advances once per 10,000 fresh requests. All three ledgers use the same input seed 4 and salt seed 92843. Arm order rotates each tick. The checker compares every retry, including the initial fill, outside the timed loops. It found zero differences in 203,906,172 results per candidate. No fresh request was refused or probe granted.

| [Matched arm](match-4-8.csv) | Owner CPU ns/check | p50 µs | p99 µs | p99.9 µs |
|---|---:|---:|---:|---:|
| Scalar | 1,519 | 1.038 | 3.312 | 110.592 |
| Existing window 8 | 1,450 | 5.144 | 41.944 | 413.000 |
| Staged 8 | 1,134 | 5.684 | 38.538 | 343.012 |

Staging saved 25.3% CPU against scalar and 21.8% against the existing window here. Its p99 was 8.1% lower than the existing window and 11.64 times scalar. All arms used the same 781,287 fresh samples. The timer starts just before preparing the sampled window and stops on the sampled callback. Scalar has an effective width of one. CPU includes calls, copies, callback work and sampling. It excludes key generation, upstream routing, barriers and result comparison. CPU sums actual owner thread time over all measured calls including denials. It is not wall time divided by the number of owners.

This trial stressed three working sets at once, with other verification processes active on the host. Interpret the absolute timings and ranking cautiously. The validation value is that the input stream, sample positions and retry delays are matched exactly.

## Rotating widths on one ledger

Both sweeps filled 100M entries then shared one continuous turnover across all eleven arms. Each arm saw about 9.09M fresh replacements plus probes, in rotating blocks. This tests one working set with different requests per arm. The timer starts at window entry after copying inputs. The CPU measurement includes those copies. The first sweep and the repeat ran in separate JVMs. Neither run is a latency measurement for an external caller.

| Mode | Width | [First CPU ns](sweep.csv) | First p99 µs | [Repeat CPU ns](repeat.csv) | Repeat p99 µs |
|---|---:|---:|---:|---:|---:|
| scalar | 1 | 818 | 1.400 | 1,369 | 1.817 |
| window | 2 | 1,054 | 2.801 | 1,597 | 3.506 |
| staged | 2 | 1,069 | 2.949 | 1,716 | 18.270 |
| window | 4 | 981 | 5.435 | 1,555 | 21.747 |
| staged | 4 | 941 | 6.467 | 1,545 | 28.284 |
| window | 8 | 959 | 22.328 | 1,559 | 43.316 |
| staged | 8 | 932 | 31.576 | 1,556 | 54.816 |
| window | 16 | 966 | 46.050 | 1,517 | 94.732 |
| staged | 16 | 922 | 68.284 | 1,513 | 112.196 |
| window | 32 | 965 | 106.893 | 1,502 | 178.591 |
| staged | 32 | 918 | 116.415 | 1,534 | 243.804 |

Width eight cost about 14% more owner CPU than scalar in both sweeps. Even width two increased p99 in both trials. Staging improved CPU modestly over warming alone at widths 4–16. That improvement shrank below 1% on the repeat, and p99 regressed at every width versus warming. Absolute timings varied substantially even on the same VM. Both sweeps recorded 1,009 reserve writes, zero reserve exhaustion and zero relocations. Each admitted all 100M fresh replacements and blocked all 3,906,172 probes. These are synthetic high-cardinality trials. Capacity pressure under arbitrary key skew is covered only by smaller tests.

## Queue under load

One selector feeds four 256-slot queues after 100M successful fills per JVM. Each phase offers one million fresh requests and 15,625 forbidden probes. Rows show fresh grants, followed by offer-to-callback and scheduled-to-callback p99 in milliseconds for dispatched fresh requests. The latter includes selector lateness. The unpaced phase has no scheduled latency. The original drain uses lookahead eight. Staging takes up to eight ready entries with no fill delay. Both drain at most 64 per call.

| Fresh offers/s | [First original](ingress-0.csv) | [Staged](ingress-8.csv) | [Repeat original](ingress-control.csv) |
|---|---:|---:|---:|
| Unpaced | 84,248 / 13.758 / — | 169,508 / 1.903 / — | 73,985 / 14.259 / — |
| 250k | 937,808 / 5.636 / 15.063 | 987,182 / 3.138 / 5.884 | 961,363 / 6.487 / 6.894 |
| 1M | 632,813 / 5.014 / 15.680 | 885,800 / 2.998 / 3.254 | 768,556 / 5.179 / 5.181 |
| 4M | 533,524 / 3.532 / 199.713 | 828,179 / 1.097 / 1.366 | 555,588 / 3.540 / 3.799 |
| 250k recovery | 859,914 / 15.548 / 19.142 | 961,145 / 8.750 / 12.432 | 978,357 / 5.117 / 5.510 |

All three runs had zero ledger refusals of dispatched fresh requests and zero grants to dispatched probes. Every missing fresh grant was backpressure at offer time. Probes dropped before delivery also receive no decision. The reported p99 excludes drops. Each ledger starts with 100M live identities. Dropped arrivals reduce subsequent live debt as old rows expire.

At 4M fresh offers/s staging granted 82.82% and its offer-to-callback p99 was 1.10 ms. The repeat original granted 55.56% with 3.54 ms p99. During recovery at 250k/s staging delivered 96.11% with 8.75 ms p99 against 97.84% and 5.12 ms for the repeat original. The first original overlapped other validation work. The measured staged and repeat phases ran without that suite. The large dispersion between controls, short phases, different drops and one staged trial prevent a stable capacity claim. A queue gain under heavy backlog can coexist with slower service for a ready request. Do not translate this result into a sustained production SLO.

## Retained storage

Three fresh allocations ([1](footprint-1.csv), [2](footprint-2.csv), [3](footprint-3.csv)) each measured 1,051,763,224 heap bytes plus 210,005,952 direct bytes. The 1,261,769,176 total is **12.61769176 B per live identity** at 100M. This includes staging scratch, the reserve and four 256-entry queues. The increase from the previous 1,261,761,672-byte WORDS control was 7,504 bytes per ledger. The remaining margin is 15,230,824 bytes. These are allocation deltas. JVM infrastructure, thread stacks, upstream buffers, benchmark input arrays and application state are outside the budget. Use these dedicated measurements because the sweep's diagnostic deltas include warm-up reclamation and exclude queues.

## Conservation and scope

- Lean proved preservation of proposal accuracy on preparation and invalidation, equality to scalar at a matching FIFO head, the projected clock identity and the charged transition's conservation inequality. For each projected identity, dispatched plus pending units and remaining credit cannot exceed starting credit plus earned refill. The proof assumes the correct head, a valid scalar transition and its charge. It covers arbitrary independent stripe state. The project axiom audit passed for 242 theorems.
- TLC explored 1,228 distinct states for three positions, two stripes, three keys, out-of-order times, callback interference and abandoned plans. It detected all three mutations involving a stale plan, a skipped stripe head and early queue release. This run used a 300 MiB TLC heap with two workers. Across the project 15 good models passed and 45 deliberately faulty configurations produced their expected counterexamples.
- Z3 passed 485 bit-vector checks including the sign-bit positions, ready masks, ring addresses and signed elapsed-time clamp. All 206 core and API JUnit tests passed. The new tests cover reserve saturation, duplicate keys, wraparound, callback failure, invalidation, validation and the global clock translation boundary. Checkstyle passed on the changed core and test sources.

These are model proofs, bounded exploration, bit-level checks and Java tests. There is no end-to-end Java memory-model proof, crash recovery guarantee or production traffic validation. The implementation assumes one owner per stripe and one producer per ingress lane.

## Reproduction

Follow the [staged driver instructions](../README.md#staging-work-across-requests). This run used a virtualized Intel Xeon Platinum 8573C, OpenJDK 21.0.13.1 with assertions and Serial GC, CPU affinity 4–8 for owner tests and 0–8 for ingress. The cpusets allow scheduling within a set. Physical isolation was unverified and this trial collected no hardware counters. The reported runs used separate JVM invocations with the driver's settings. Run the trial set on a dedicated host before relying on a relative performance difference.

## Next experiment

Keep dispatch scalar. Isolate the cost of a single random exact lookup on a dedicated host, pairing the existing scalar WORDS path with a diagnostic that reads just the two home descriptors, then another that also verifies the exact payload. Use the same address stream and report the incremental CPU, cache misses and request p99. Keep the read-only diagnostics outside the admission API. If even the descriptor reads consume the budget, changing callback scheduling cannot close the gap on this hardware.
