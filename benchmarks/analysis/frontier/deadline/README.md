# How much legitimate traffic finishes before its deadline?

**Decision.** Keep sustained pacing for the next experiment. Test a grace period without withholding overflow rows. Keep expiry optional and leave predictive refusals and the open floor off by default. The [earlier queue comparison](../ceiling/incident/README.md) measured latency among survivors and varied multiple controls together. It cannot establish an intrinsic latency improvement.

## Count every scheduled offer

[ScheduledTrial](ScheduledTrial.java) schedules four million offers over two seconds against a 100M-identity BLOCKED ledger. Each group of 500 contains 400 bots routed to owner zero, 15 legitimate open and 85 verified offers distributed over both owners. No bot has verified status. The simulated issuer accepts about 80% of open users and 1% of bots. All arms use the same 32-entry mailbox design. A timely grant finishes the admission batch strictly before the scheduled deadline. Late grants spend quota. A successful grant is a local admission decision, excluding network, authentication and downstream completion.

Each study runs eight JVMs. Within each JVM the eight arms rotate through a balanced order after warmup. Each arm sees different keys and inherits prior storage occupancy. Intervals below use paired differences across JVMs and Student's t with seven degrees of freedom. These are exploratory, unadjusted intervals. The shared Java 21 VM overlapped renewal and validation work. The selector ran in the same JVM as the owners. Each JVM warmed up with half a trace and the final arm in the study. Nominal open-loop scheduling retains late offers in the denominator, but cannot eliminate generator stalls.

### At 20 µs, expiry mostly shifts grants from late to timely

Both arms use owner-local audits and a fixed 10% open floor. With expiry enabled, the selector rejects already-late offers and the owner skips stale work at drain start. With expiry disabled, the same clock still scores completion.

| Mean per JVM | Expiry off | Expiry on | Paired change, approximate 95% interval |
|---|---:|---:|---:|
| Timely legitimate / 800,000 | 76,564 | 103,584 | +27,021 [17,717, 36,324] |
| Late legitimate | 45,477 | 21,408 | −24,069 [−32,651, −15,487] |
| All legitimate grants | 122,040 | 124,992 | +2,952 [−1,749, 7,653] |
| Legitimate refused before selection | 141,482 | 291,828 | +150,346 [107,406, 193,287] |
| Timely bot / 3,200,000 | 8,978 | 12,261 | +3,283 [2,270, 4,297] |

Of the gain in timely legitimate grants, 23,083 were verified and 3,690 had newcomer tickets. Unaided open users gained 248 [−2,240, 2,735]. The conditional p99 is unsuitable as a rollout criterion. With expiry, 21.8% of legitimate offers were already late at the selector. A dedicated-host follow-up should pin a separate generator, record actual ingress, and report both the full denominator and the distribution of generator lag. Repeat with independently shuffled legitimate arrivals because the current trace groups them after a burst of bots.

Relative to an adaptive floor alone, the early no-credit check added 84 timely legitimate grants [−5,582, 5,750]. Combining it with the 2% pressure budget and eager purge changed that count by −6,506 [−15,310, 2,298]. The purge arm also enables pressure. These data give no reason to enable the extra controls.

[Per-JVM outcomes](results/blocks.csv) · [All dispositions](results/dispositions.csv) · [Paired differences](results/intervals.csv)

### At 50 µs, separate expiry, floor and audit effects

The second study crosses all eight combinations of expiry on/off, 10%/zero floor, and local sampled/global manual reports. Each contrast averages its four matched differences within each JVM before computing the interval. Switching report type changes both scope and estimation method.

| Change | Timely legitimate | Timely unaided open | Timely bot |
|---|---:|---:|---:|
| Enable expiry | +20,080 [15,917, 24,242] | +525 [−250, 1,300] | +2,115 [1,269, 2,961] |
| Use a 10% floor | −328 [−4,730, 4,074] | −74 [−791, 644] | +66 [−709, 842] |
| Use owner-local sampling | −1,136 [−6,421, 4,148] | +6,072 [4,592, 7,553] | −354 [−1,101, 394] |

Owner-local sampling also cost 7,026 timely verified grants on average. Expiry reduced selected work by about 240k/s and increased early legitimate refusals by 152,439. Changes in sampled queue residence p99 were inconclusive. The two studies use different policies and timings, so the difference between studies does not identify an optimal deadline.

Expiry increased timely legitimate grants, timely bot grants and early legitimate refusals in all eight JVMs of each study. Dropping any one JVM left the mean timely legitimate improvement between 24,553 and 29,945 at [20 µs](results/expiry.csv) and between 18,720 and 21,210 at [50 µs](results/cross-expiry.csv). Shared host bias can persist across every JVM.

[Factorial effects](results/effects.csv) · [Blocks](results/cross-blocks.csv) · [Dispositions](results/cross-dispositions.csv) · [Contrasts](results/cross-intervals.csv)

Each disposition file includes a good subtotal equal to verified plus open. Do not add all four group rows. The p99 fields in block files take the maximum across owners (and legitimate classes for grant latency). Queue age and generator lag are sampled. All grants in the same batch share its completion timestamp. The grant distributions use all successful observations, including late decisions.

### A floor can help when the verified population is compromised

In a separate [synthetic audit](../ceiling/incident/AuditTrial.java) with 1% bot eligibility, full labels and eight seeds, the fixed floor reduced legitimate grants per 100 permits from 92.60 to 88.64 in the calibrated clean window. During the second window with all 400 bots verified, the zero, fixed and adaptive floors delivered 26.30, 27.29 and 27.35. The adaptive rule selected 9% there. Targeted 50% label censoring kept it at zero. This test omits queue pressure and placement failures. [All windows](results/quality.csv) use −1 to denote adaptive sizing.

## Renewal continuity under sustained pacing

[LongRun](LongRun.java) replays 100M incumbents in 105M slots. Every 1,000 renewals, 100 fresh identities arrive immediately before that block. Each simulated day uses the rounded ledger period. All owners have the same pacing rule. The ten-day run splits owners between unguarded placement and 1 ms grace plus one held overflow row per region. Across both groups, 48,199,903 of 50M nominal fresh slots were used (96.40%). Every owner-hour served at least 39,506 fresh identities. All 46 misses in the unguarded group followed observed displacement at the exact renewal boundary. The guarded group missed zero. The owner populations differ.

Swapping policies for four days yields a matched comparison on 400M renewals per policy. Grace plus one withheld row prevented 24 observed misses at a cost of 19,363 fresh grants. Separating the two controls over the first two days gives the following [matched totals](results/grace.csv).

| Policy | Renewal misses / 200M | Fresh grants / 20M offers | Fresh grants lost vs control |
|---|---:|---:|---:|
| Unrestricted | 13 | 9,709,047 | 0 |
| 1 ms grace only | 0 | 9,708,988 | 59 |
| 1 ms grace and one held row | 0 | 9,701,814 | 7,233 |

Grace delays reuse of another principal's expired row. It does not extend that principal's debt. These observations cover one deterministic trace. The separate [16-row trial](results/headroom.csv) used a different placement setup and cannot isolate the effect of those rows. [Daily counters](results/renewals.csv) use day zero for totals.

### Delayed renewals expose an exclusive boundary

For each new period, shift the whole arrival schedule by an additional 1 ms relative to the prefill cadence. A successfully renewed incumbent is then due 1 ms before its next attempt. Fresh offers still precede each block. Use zero held rows and change only the grace interval between runs.

| Grace | Observed boundary displacements | Misses / 200M attempts | Fresh grants |
|---|---:|---:|---:|
| 1,000,000 ns | 19 | 10 | 9,708,959 |
| 1,000,001 ns | 0 | 0 | 9,709,094 |

The ledger allows reuse at equality. All ten missed renewals had a displacement witness. The extra nanosecond tests the comparison operator. Real delays vary, so size grace above measured renewal lateness and test the cost at that setting. The small fresh-grant difference is specific to this placement history. Neither arm demonstrates a guarantee with arbitrary jitter, concurrent unrestricted writers or failover. [Lag counters](results/lag.csv) · [Integration guide](../../../../docs/INCIDENT_CONTROL.md)

### Grace alone under variable delay

Use `owned.freshGateForRenewalDelay(1_000_000L)` for an inclusive bound of 1 ms. This adds one nanosecond to the exclusive grace threshold and holds zero overflow rows. The original overloads keep their previous behavior. An unrestricted renewal can still reuse another expired row. The API provides a conditional placement safeguard, not guaranteed renewal service.

The [paired replay](results/jitter/) starts with 100M identities per JVM. Both arms use the same deterministic schedule. For each block of 1,000 incumbents and 100 fresh identities, shift the schedule by day × 500 µs plus a seeded offset from 0 to 500 µs. Successive shifts differ by at most 1 ms and preserve order. Recorded inter-period delays ranged from 4,265 to 999,997 ns. Within each block, fresh offers still come first. There is no independent per-request jitter.

| Two simulated days per arm | Renewal misses / 200M | Boundary displacements | Fresh grants / 20M |
|---|---:|---:|---:|
| Unrestricted | 13 | 20 | 9,708,829 |
| Inclusive 1 ms, no held rows | 0 | 0 | 9,708,594 |

The guarded arm lost 235 fresh grants (0.00242% of control grants). All 13 misses had displacement witnesses. Both arms checked immediate retries on a sample of successes. These are counts from a single trace, not tail-latency measurements. Recheck with `python3 jitter.py results/jitter 2` from this directory. After compiling the normal suite, run `WORK=/path/to/compiled/work DAYS=10 bash jitter.sh` for longer coverage.

## What the checks establish

* The [Lean module](../../../../formal/lean/Deadline.lean) checks 12 results including credit bounds, pressure accounting, and a conditional tie rule. It does not verify the complete Java implementation.
* [TLC](../../../../formal/tla/Deadline.tla) visited 12,682 states with six offers, two queue slots and two inventory slots. Three faulty versions violate conservation. [Java replay](Refinement.java) matched 21,598 transitions using one producer, one owner, a set-backed key gate and serialized actions.
* [JCStress](stress/MailboxPublication.java) passed 14 configurations of the single-slot publication and reuse test. This covers a specific memory-ordering scenario. It cannot establish scheduling progress.
* [ProgressTrial](ProgressTrial.java) reproduced the earlier watchdog symptom. On one virtual CPU the spinning pair had delivered 29,480 items at 20 seconds and 44,120 at the 30-second cutoff. With yielding it completed 250,000 in 285 ms. Both two-CPU configurations completed. This supports starvation as a possible explanation for the old timeout. The original failure lacks a trace that would settle the cause.

## Reproduce

Use Java 21, Linux CPU affinity, Python 3, the pinned dependency hashes, and a fresh working directory. The full script runs the timing and simulated workloads sequentially. For release measurements run on dedicated hardware and retain the raw counters.

```bash
here=benchmarks/analysis/frontier/deadline
export WORK="$(mktemp -d)"
CPUS=6-8 RENEW_CPUS=0-3 bash "$here/run.sh"
TLA_JAR=/absolute/path/to/tla2tools.jar bash "$here/verify.sh"
(cd formal/lean && lake build Deadline)
```

To rebuild tables from an extracted evidence directory, run `python3 -B "$here/summarize.py" /path/to/evidence`. The script checks offer accounting, population matching, timing classifications, the predictive refusal budget and both lag configurations. Use `--queue` to process only the timing and quality studies.
