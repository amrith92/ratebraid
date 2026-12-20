# Ratebraid admission ceilings

See the [follow-up experiment](SURVIVAL.md) for the integrated storage planner, audited priority and bounded newcomer lane.

The most useful design variable in this test is the **duration for which legitimate service must survive**. A budget that wins a short throughput contest can exhaust its headroom before an incident ends. With 100M initial daily identities and two million offers/s, the 71,423 grants/s configuration retained 96.9% of the total legitimate grants of the 100,000/s configuration. It still delivered 56,637 legitimate grants/s in the last ten seconds, versus 191/s. That is a finite-episode comparison. It cannot be sustained for a day.

This is a research harness above the frozen ledger at [073724e](https://github.com/amrith92/ratebraid/commit/073724e0eabb2d342839ce5c8f13c2e9c1103002). Production behavior is unchanged. See the [model, assumptions and sources](MODEL.md), [Lean results](../../../../formal/lean/Ceiling.lean) and [standalone calculator](ceiling.py).

## 1. Identity quality

[Quality.java](Quality.java) preloads BLOCKED with 100M daily debts. Each ready set offers 85 verified good, 15 open good and 400 fresh attacker identities, with m of those attackers holding valid credentials. All attackers precede good requests. Each arm sees distinct keys at the same virtual time. Service fully replenishes between sets. A grant is tested immediately for a forbidden retry. Any fresh-key denial aborts the comparison. Each cell below is the mean number of legitimate grants out of 100 available, with 256 sets per cell.

| Compromised among 400 bots | Current verified FIFO | Shuffle both classes | Quality-aware endpoint | Blind lottery |
|---:|---:|---:|---:|---:|
| 0 | 85.53 | 85.54 | 85.57 | 20.11 |
| 10 | 80.36 | 80.89 | 81.00 | 20.01 |
| 40 | 50.34 | 61.49 | 61.73 | 19.99 |
| 71 | 19.45 | 49.41 | 49.61 | 19.93 |
| 90 | 0.49 | 44.25 | 44.22 | 20.20 |
| 340 | 1.86 | 20.08 | 20.11 | 19.98 |
| 400 | 10.00 | 26.07 | 29.93 | 20.20 |

[Full sweep](results/quality.csv) · [Target thresholds](results/targets.csv) · [Model comparison](results/fit.csv).

The endpoint is an offline upper bound in expectation, given class quality and the service constraints. It selects a floor using known contamination counts, then uses a fresh draw. Individual sample means can cross. The blind arm removes the protected restriction. The current gate randomizes only open order. The shuffle arm randomizes input before calling the unchanged gate. The test uses deterministic seeds for repeatability.

An order-aware model with no fitted parameters predicts FIFO with RMSE 0.052 and shuffle with RMSE 0.165 grants on 13 levels excluded from fitting simple alternatives. Linear fits on the remaining 11 levels give 25.818 and 11.660 respectively. The split uses divisibility by 40. These are diagnostics on a designed trace, not estimates of real-world compromise probabilities. The causal assumptions are fixed eligibility, independent draws and attacker-first arrival.

**Trust boundary.** The mock accepts only a server-provided session matching the canonical subject, configured issuer and audience, with binding, freshness and no revocation. Negative cases are checked in the harness. Production must validate the session with the trusted authentication component before this boundary. Keep one canonical principal across token renewal, network rotation and overlapping sessions. Missing verification gives no protected status. Never map client headers to priority directly. Bound issuance and compromised-account throughput per issuer or tenant. Track independently adjudicated abuse by class, with audit sampling on refusals as well as grants to limit selection bias. Use a lower confidence bound on verified quality and upper bound on open quality before giving strict priority. No issuer, credential verification service, adjudicated labels or production precision estimates were available. A genuine compromised session still passes every modeled check.

## 2. Newcomer opportunities

[Pacing.java](Pacing.java) runs a separate 100M prefill with a 2M rolling open allowance and burst of 40. It spends only after a key succeeds. An additional open permit appears every 43,201,119 ns. This is a simulated clock and a queue of already-ready candidates. The prior hard ceiling admitted no newcomers after the rotating prefix. Pacing admits 232 of the next 150,000 legitimate open requests. In the subsequent 30 seconds of mixed demand, 694 open grants reached 30 good newcomers out of 450,000 offered. The model expected 25.08. There were at most 43 consecutive empty one-millisecond ticks with sustained eligible demand in every phase. [Phase results](results/pacing.csv).

Randomizing helps against arrival order. At zero compromise 146 of 256 current sets still gave zero legitimate open grants. A lottery cannot ensure individual service against unlimited identities. To exceed the ceiling, reduce competing eligible attack identities through bounded issuance or separate scarce evidence, increase the class allocation, or shorten the policy lifetime when semantics permit. The additional pacing check is experimental and can scan many losing candidates. It is not part of the queue trial.

## 3. Queueing and exhaustion

The [queue harness](QueueTrial.java) uses a selector and two single-owner workers, 256-entry SPSC mailboxes, ready sets of up to 32, 30 protected and 20 shared credits per owner and an open floor of five. Chunks of 500 requests contain 400 rotating open attackers, 15 open good and 85 verified good, in that order. There is no waiting to fill a set. The skew generator chooses attacker keys that route to owner zero, sending around 90% of requests to that owner. The other owner gets only legitimate traffic. This artificial skew can improve aggregate goodput by isolating some good requests. It is not a model of how an external attacker obtains routing information.

Each long trial begins with 100M simultaneous daily debts and the same key stream. Seven consecutive 20M-offer phases at a scheduled two million/s drain at their boundaries. Debt and credits persist, with no daily expirations. Rates use active phase durations, excluding setup and inter-phase gaps. The budget periods are 1 ms, 1.4001 ms and 1.8 ms for an aggregate burst of 100.

| Service allowance /s | Legitimate total | Mean legitimate /s | Final 10s legitimate /s | Final queue drops | Final p99 local decision | Final p99 scheduled |
|---:|---:|---:|---:|---:|---:|---:|
| [100,000](results/soak.csv) | 4,196,996 | 59,933 | 191 | 86.95% | 3.81 ms | 4.54 ms |
| [71,423](results/boundary.csv) | 4,067,271 | 58,098 | 56,637 | 14.99% | 2.28 ms | 3.64 ms |
| [55,556](results/horizon.csv) | 3,162,644 | 45,177 | 44,910 | 7.83% | 1.20 ms | 16.11 ms |

The first ten seconds at 100k/s predict nominal depletion in 52.49 seconds. A few placement refusals occur earlier. The first severe throughput drop occurs in the 50–60s stage. The final additional population is 5,103,404, including internal reserve capacity. The 71,423/s trial uses 4,884,853 additional entries with 466,908 key refusals. At 55,556/s there are 12 key refusals. Aggregate headroom alone cannot guarantee placement. Treat the boundary setting as a candidate when 70 seconds is the target, not a universal maximum. The 100k/s arm wins on total grants. The boundary arm wins on worst ten-second goodput among these three.

The [load ladder](results/queue.csv) also compares balanced and skewed arrivals through overload and return to 100k offers/s. The 6M/s target overloaded the selector itself. Achieved offers including drain were 4.49M/s balanced and 4.11M/s skewed. Do not treat the scheduled rate as achieved. At 2M/s, the maximum owner p99 local time was 0.45 ms balanced and 1.26 ms skewed. At 6M/s scheduled p99 reached seconds due to sender lag.

**Measurement limits.** The local timer begins after waiting until the scheduled offer and before generating and routing the key. It ends when the owner finishes deciding the set. The queue timer includes routing. Scheduled time includes selector lag. The harness samples approximately one in 128 queued decisions and reports the larger owner p99, excluding drops which are counted separately. These are not request-to-backend network latencies. Identifier classification is synthetic. The service path uses a seeded generator. The shared Linux VM reported a Xeon Platinum 8573C. The Java 21 processes used CPU sets 6–8 for queueing and individual CPUs for policy tests. Cores were not isolated, guest steal was present and hardware counters were unavailable. All long arms are single runs. Dedicated hardware validation, repeated forks, network and real issuer cost remain outstanding.

## Reproduction

Run from the repository root with JDK 21, Python 3, bash, curl and taskset. Set CPUS to three free physical cores and CORE to one of them on a dedicated machine. Preserve the raw directory and record machine and JVM metadata. For a release decision, repeat each arm on an idle host with varied seeds and reversed ordering and assess deadline misses including dropped offers.

```bash
d=benchmarks/analysis/frontier/ceiling
python3 "$d/ceiling.py" --c 90 --r 310
python3 -B "$d/check.py"
export WORK=$(mktemp -d) CORE=2 CPUS=0-2
bash "$d/run.sh"
(cd formal/lean && lake build Ceiling && bash ../../benchmarks/analysis/placement/axioms.sh)
```

The calculator enumerator checked 16,384 input tuples. Replay checks cover 24,576 ready sets, every integer compromise level, four pacing phases, ten load stages and three 70-second experiments. Thirteen new Lean theorems use only allowlisted axioms. No runtime code or production defaults changed.
