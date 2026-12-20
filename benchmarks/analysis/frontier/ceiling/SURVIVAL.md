# Incident admission with 100M live debts

[Follow-up with queue tails, conditional sampling and three-day renewal](incident/README.md)

The [owner guard](../../../../docs/SURVIVAL_ADMISSION.md) is experimental. Its decision combines three budgets. The key ledger protects identities, a service bucket caps downstream work, and a spending schedule limits the rate of adding live debts. All three must allow the request. The ordinary and newcomer lanes use separate shares of service and inventory.

## What an issuer must achieve

[PolicyReplay](PolicyReplay.java) starts with 100M live daily keys in BLOCKED. It runs 128 sets per cell, 70 cells, with distinct fresh keys and fully replenished service. Every grant is checked for forbidden retry. Each cell has a new guard and disjoint key range. The physical ledger is reused for cost. No added debt expires and the harness aborts on a fresh-key refusal. The 500 candidates per set are 400 bots arriving first, 15 good open users and 85 good verified users. Of the bots, m hold valid verified identities. Legitimate open eligibility is 80%. There are 90 ordinary and 10 ticket permits, 128 ticket slots per millisecond and one draw per principal. A failed issuance competes as ordinary. An issued ticket that loses its draw cannot try both lanes.

| Verified bots out of 400 | Current audit | Lagged clean audit | No audit | Conditional class ceiling |
|---:|---:|---:|---:|---:|
| 0 | 92.45 | 92.55 | 24.00 | 92.51 |
| 10 | 88.06 | 87.95 | 24.32 | 88.04 |
| 40 | 68.96 | 68.87 | 24.17 | 68.86 |
| 90 | 51.59 | 51.52 | 24.55 | 51.63 |
| 200 | 35.60 | 35.20 | 24.60 | 35.38 |
| 340 | 25.76 | 27.21 | 25.77 | 27.43 |
| 400 | 25.55 | 25.24 | 26.12 | 28.52 |

Entries are good grants per set with 1% eligibility among open bots. The first three columns are measurements. The ceiling is an expectation, so finite samples can exceed it. The synthetic current report supplies the original class counts multiplied by 100. The lagged report assumes zero compromise and remains within its TTL. The current report switches to neutral at the 340 case. **The original open population differs from the applicants left after issuing tickets.** Reports should represent the remaining population in each owner and lane. Mistaking the original mix for that residual population explains why the current audit can lose to old priority. Even a flawless account check only establishes control of that account.

[The occupancy model](credential_model.py) starts with no tickets. At state (b,g) each new applicant with eligibility probability p takes a slot with probability p × (128 − b − g)/128. Otherwise the state stays unchanged. Apply this first to 400 − m bots, then to 15 legitimate applicants. This integrates collisions and arrival order assuming independent, uniform slots. For I = b + g, expected good ticket grants are min(10,I) × g/I, with zero for I = 0.

The remaining classes have sizes V = 85 + m and O = 415 − m − I. If x of the 90 ordinary grants go to verified candidates, expected good ordinary grants under exchangeability are

    x × 85/V + (90 − x) × (15 − g)/O.

Take an empty class contribution as zero. The objective is linear. Evaluate both endpoints max(0,90 − O) and min(90,V) and retain the better one for the class ceiling. This oracle knows residual class counts and can drop the reserve. It cannot pick individual legitimate requests within a class or exchange ticket capacity. The priority rule uses the high endpoint. The neutral rule obtains 90 × (100 − g)/(500 − I) in expectation. The model conditions on the guard's priority decision. It assumes no losses before selection and full ready sets.

Across the [70 cells](survival-results/survival-model.csv), mean absolute error versus the measured cell means was **0.175 good grants per set** without fitting a parameter. The oracle falls from 80.42 to 79.73 as verified bots rise from 20 to 21 at 1% open bot eligibility. At zero verified compromise the model puts the five-good-ticket threshold at **2.83%** open bot eligibility. Measured good ticket grants fell from 9.88 to 7.42, 1.93 and 0.18 as leakage rose from 0% to 1%, 10% and 50%. These thresholds depend on this mix and issuer. They are unsuitable as universal defaults.

## Queue replay

[QueueTrial](QueueTrial.java) uses one open-loop selector, two owners, 256 entries per mailbox and sets up to 32. Each run starts at 100M daily debts. All bots route to owner zero, while legitimate keys split by hash. This induces roughly 90/10 skew. Each of seven consecutive ten-second stages offers 20M fresh requests including 4M legitimate, with no reset of the ledger or service. There are no compromised verified identities here. The large ready-set model above cannot predict losses, singleton batches or placement failures in these runs.

The fixed baseline uses the previous 60 protected and 40 shared service credits across both owners, a combined open floor of ten and a 1.4001 ms refill period. The new configurations use 90 ordinary and ten ticket credits per millisecond across both owners. They pace the five million nominal spare slots over 71 seconds, including 350,000 newcomer slots per owner. There is no safety margin in this stress test. Eligibility is 80% for good open users and 1% for open bots. Each owner has 64 ticket slots with a 1 ms TTL. The simulated audit uses one global clean population and lasts 120 seconds. Only the cross-set reserve changes between unreserved and protected. The baseline comparison changes several controls together.

| Configuration | Good grants | Verified good | Open good incl. tickets | Final good/s | Queue drops | Final local p99 | Final scheduled p99 |
|---|---:|---:|---:|---:|---:|---:|---:|
| Fixed | 3,818,295 | 3,080,621 | 737,674 | 55,071 | 18.61% | 0.91 ms | 62.85 ms |
| Paced, no reserve | 2,978,485 | 1,935,609 | 1,042,876 | 41,293 | 5.37% | 6.03 ms | 9.81 ms |
| Paced, 85% reserve | 4,410,422 | 3,643,874 | 766,548 | 62,329 | 14.39% | 2.14 ms | 124.50 ms |
| 85% repeat | 4,403,549 | 3,663,241 | 740,308 | 60,071 | 22.47% | 3.28 ms | 12.76 ms |

The two protected runs delivered 15.3–15.5% more good grants than fixed pacing. Between 95% and 100% of that gain came from verified users. Of the 28M good offers, just 15.7–15.8% succeeded. The reserve cost 26.5–29.0% of the open successes relative to the unreserved policy. Only 319–322k legitimate open grants in the protected runs lacked a ticket. There is no evidence here of a reliable gain for unaided newcomers. The repeat dropped more than one in five offers. In both runs the slower final local p99 and over half a million key refusals argue against enabling this by default. Tail columns are the worse owner's sampled p99 in the last ten seconds. They are neither whole-run percentiles nor per-grant costs.

**The rate cannot last.** At 100M incumbents, five million nominal spare slots and no expiry, 70 seconds at the measured grant rates consume over 98% of spare capacity. If those incumbents renew forever, ideal steady state permits at most 57.87 additional fresh daily debts/s. Recycling the entire 105M permits at most 1,215.27/s. The planner distributes the remaining headroom over a chosen duration. It cannot extend daily service at incident rates. The next decision is the minimum acceptable goodput for unaided open traffic and how much fresh debt the service can fund over a full day.

The queue trials used a shared VM, JDK 21, CPU affinity 6–8, a 4 GiB heap limit and deterministic replay randomness. Other tests and the identity sweep overlapped parts of the first two trials on separate virtual CPUs. The protected repeat followed the fixed run after those tests finished. No controlled claim about latency follows. Input-to-decision time starts at the selector before routing. Scheduled latency also includes generator lateness. Both sample about one in 128 enqueued offers, omit dropped offers and stop at the owner's decision. Real authentication, network, transport and response delivery are absent. See [stages and tail measurements](survival-results/survival-stages.csv), [totals](survival-results/survival.csv) and [all identity cells](survival-results/survival-quality.csv).

## Reproduce

From repository root, select available Linux CPU IDs and a writable work directory. The script verifies benchmark dependency hashes and runs each queue arm in a fresh JVM. Timing results will vary.

```bash
here=benchmarks/analysis/frontier/ceiling
python3 -B "$here/credential_model.py"
WORK="$(mktemp -d)" CORE=4 CPUS=6-8 bash "$here/survival.sh"
(cd formal/lean && lake build Survival)
bash formal/check-tlc.sh /absolute/path/to/tla2tools.jar
```

For saved raw data, run `python3 -B "$here/survival.py" /path/to/extracted/archive`. It checks per-owner lane limits, offer accounting, the identity grid and class counts before emitting summaries. The arithmetic proofs cover a model. During testing, a lottery loop missed the storage cap when service credit was higher. Both lane paths now have regression cases for that discrepancy. The separate policy replay also asserts the intended 85/15 split. Results here use the corrected code.
