# Ratebraid • Retry-aware exact reserve

A refusal can indicate that a customer has already spent a permit. Treating every such refusal as a collision lets retries exhaust the exact reserve. The candidate requires a mismatch in a six-bit part of the granting key’s hash before it marks a group for promotion. A mark never grants a permit. The next eligible holder can be stored in full, leaving the short tag available to its neighbour.

## Same accounts, one refill later

Each row is a separate matched pair with placement seed 17. Every initial refusal was offered again at its own 64-second boundary. Both arms reached the indicated number of simultaneous account debts before the return. True retries sampled every 64th position were checked immediately and one nanosecond early. The service allowance had headroom.

| Live debts | Initially refused | Recovered by candidate | Recovery | Return denials, baseline → candidate | Previous winners lost, candidate |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1M | 466 | 457 | 98.07% | 466 → 9 | 0 |
| 10M | 5,773 | 5,677 | 98.34% | 5,773 → 96 | 0 |
| 100M | 73,194 | 71,988 | 98.35% | 75,303 → 3,315 | 2,109 |

The compacting control recovered zero of the initial misses in each pair. The table distinguishes the initial cohort from previous winners who lost a renewal. Previously refused identities remain in the scored population throughout the comparison. Extra attempts to top up debts were recorded separately.

| Live debts | Both passes, scored false denials | Including top-ups | Reachable bytes, baseline → candidate | Candidate tag positions | Exact slots per stripe |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1M | 932 → 475 | 932 → 475 | 9,991,256 → 9,981,536 | 1,142,384 | 64 |
| 10M | 11,546 → 5,869 | 11,562 → 5,877 | 99,991,256 → 99,981,536 | 11,713,472 | 512 |
| 100M | 148,497 → 76,509 | 148,659 → 76,586 | 962,242,520 → 962,232,800 | 113,449,184 | 4,096 |

The candidate uses a smaller main array to pay for exact records. The reported maximum is the reachable limiter graph at the measured checkpoints. It excludes driver and JVM overhead. These sizes assume one eligible account policy with 64 stripes and a pinned service.

## What changed when I turned the retries up?

At 1M, sums over three placements of the same names give 1,398 initial refusal events. The placements reuse the same names, so these counts can include a person more than once. The previous owner prototype is specific to this size. Both reserves faced the same first refusal sets by checksum.

| Early and immediate checks | Original exact reserve recovered | New reserve recovered | Return false denials, original reserve → new |
| --- | ---: | ---: | ---: |
| None | 1,338 (95.71%) | 1,370 (98.00%) | 62 → 30 |
| Every 64th position | 405 (28.97%) | 1,370 (98.00%) | 995 → 30 |
| Every winner | 20 (1.43%) | 1,370 (98.00%) | 1,380 → 30 |

The two extreme retry settings produced the same account-by-account outcomes in separate diagnostic runs. The 28 initial refusals that remained refused shared the six extra bits. Two previous winners also missed the first renewal. These six bits cannot distinguish every pair. Under independent uniform bits the chance of an extra match, conditional on the primary collision, is 1/64. This calculation describes one pair. It gives no guaranteed aggregate recovery rate.

A separate 1M replay used off-grid timestamps and three complete retry sweeps before any account refilled. All 2,998,734 retries of paid accounts were refused, as were 1,266 still-eligible attempts from the initially refused cohort. On the first return 413 of 422 recovered (97.87%). The recovery count stayed at 413 through pass 20. Across those 20 passes and the eligible retry attempts, false denials fell from 9,725 to 1,860, excluding top-ups. The remedy operates at renewal. It does not compensate an earlier eligible refusal while a conflicting debt remains live.

## Return decision latency

| Live debts | Median µs, baseline → candidate | p99 µs | p99.9 µs | Max ms |
| --- | ---: | ---: | ---: | ---: |
| 1M | 0.732 → 0.992 | 2.114 → 2.694 | 194.000 → 131.000 | 33.201 → 23.442 |
| 10M | 1.152 → 1.242 | 2.024 → 2.114 | 70.231 → 42.189 | 92.199 → 76.109 |
| 100M | 1.783 → 2.074 | 3.807 → 4.628 | 138.000 → 261.000 | 630.565 → 667.385 |

At 100M the two largest return-pass differences worth watching were p99, up about 22%, and p99.9, up about 89%. Both arms lost 2,109 previous winners on renewal. The gain came from 71,988 first-pass refusals getting through at the boundary. Of that original cohort, 1,206 remained refused. The large replay did not log individual reasons. The candidate took 435.7 seconds to process the scored return loop and its probes, versus 370.0 seconds for the baseline.

All original decisions are included. These are histograms from single-caller, supplied-time replays on a shared VM. They cannot establish sustained throughput, arrival-to-completion latency or a reliable latency ranking. The shorter timestamp horizon entails more frequent per-stripe translations. Test that cost at the intended refill rate before deploying.

## Verification and decision

The model checks cover conservation, exclusive ownership, safe reuse, whole-transaction debit and no charge on refusal. The compiled packing and eight-way reserve methods were checked symbolically, with 2,816 bounded scenarios through the compiled staged path. Standalone Java checks include real alias pairs, refused service, duplicate keys, concurrency, fractional time and wraparound. These results are conditional on the model assumptions, including lock discipline, normal completion and conservative fallback. They do not prove end-to-end JVM correctness or a universal recovery rate.

Keep the candidate opt-in. Persistent alias failures survive when the extra bits coincide. New customers, many colliding names, a saturated reserve and changing traffic can produce different outcomes. The main operational trade-off is an extra exact lookup and a shorter deadline horizon. This directory contains the recorded data, protocol and audit. No production traffic was used.
