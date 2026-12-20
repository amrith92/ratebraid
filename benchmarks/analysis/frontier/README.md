# Ratebraid admission frontier

**Freeze storage. Offer the guard only to operators with trustworthy classification and an explicit headroom budget.** The dense layouts save about 45% of the memory of the primitive ring. The ring is faster on mean replacement cost and much more predictable under saturation. The most effective intervention here was limiting the population that rotating open requests could occupy before legitimate requests arrived.

Storage baseline [4f6a6d7](https://github.com/amrith92/ratebraid/commit/4f6a6d78bb4695c0c79b68fbd6a119e5e11fc361). The only added production class is [ReadyAdmission](../../../core/src/main/java/io/ratebraid/core/ReadyAdmission.java). It is experimental and opt-in. No limiter default or storage path changed.

## What protected legitimate traffic

The test starts with 100M simultaneous, independently budgeted daily debts in BLOCKED. Two independent JVMs receive the same sequence of fresh keys. A service allowance of 100 per simulated millisecond has 60 protected and 40 shared permits, with an open floor of 10 per ready set. The flood supplies 40 rotating open keys per tick, within the full open service rate. It still consumes practically all spare space. The optional cap applies only to new open debt and starts empty. These parameters illustrate the mechanism. No training data was used to fit them.

| Phase | Service policy alone | Plus 2M open debt ceiling |
|---|---:|---:|
| Attack grants out of 6.25M | 5,055,269 | 2,000,000 |
| Next 850,000 verified legitimate | 34,282 | 850,000 |
| Next 150,000 open legitimate, interleaved | 6,231 | 0 |
| Total legitimate success | 4.05% | 85.00% |
| p99 per 100-request legitimate set | 2.247 ms | 0.382 ms |
| After 65 complete bins of silence | 1M / 1M | 1M / 1M |

[Headroom results](results/headroom.csv). Every successful key was immediately probed again. Zero forbidden grants. The cap protects a class by withholding space. Any sufficiently long open flood can exhaust that class for roughly a day here. It does not identify attackers. Verified traffic itself can saturate storage. The recovery test is a jump in simulated time, so it establishes no wall-clock recovery SLO. The 65-bin bound releases each count within 65 × ceil(D/64) nanoseconds for lifetime D.

For deployment, first budget maximum existing live debt, ongoing verified debt and a placement margin. Give only the remaining allowance to the open class. Size by owner and policy. Do not deploy hard priority when credible verification is missing. A full shared ledger can reject a protected grant even with plenty of service permits. The cap cannot repair earlier saturation. Under skew, aggregate spare space need not be locally usable.

## Does the allocator converge?

[Derivation](THEORY.md) and [Lean](../../../formal/lean/Frontier.lean). With v verified and a open independently eligible requests, p protected and s shared permits, floor f, take g = min(a,s,f). The best eligible verified count X is min(v,p+s−g). The best remaining open count Y is min(a,s−max(0,X−p)). The implementation realizes both in the current ready set, without observing future demand, waiting for a batch or tuning feedback gains. The result assumes fixed eligibility and verified quality at least as high as exchangeable open quality. There is no general online optimality across sets. After earlier open spending, only the remaining protected share is isolated.

[Seven-arm replay](results/goodput.csv). Means are legitimate grants per ready set at a prefill of 100M, with spare key capacity. All rows below offer 100 legitimate requests. There are 256 rounds per mix. Attacker labels appear only in the scorer. The allocator sees a server-issued verification flag. The deterministic baseline prioritizes verified requests and spends shared surplus in FIFO order. The lottery uses the same verified priority and a configurable floor. The uniform arm ignores verification and shares all 100 permits.

| Mix | FIFO | Static 60/40 | Priority FIFO | Uniform | Floor 10 |
|---|---:|---:|---:|---:|---:|
| 400 rotating bots first, 15 open and 85 verified good | 0 | 60 | 85 | 20.09 | 85.54 |
| Immediate shift to 95 verified and 5 open, no bots | 100 | 65 | 100 | 100 | 100 |
| Same rotating attack, open processed before verified in separate sets | 0 | 60 | 60 | 3.49 | 61.44 |
| All legitimate open | 100 | 40 | 40 | 100 | 40 |
| 900 indistinguishable bots, 100 open good | 0 | 0 | 0 | 10.11 | 3.98 |
| 100 verified bots first, 60 verified and 40 open good | 40 | 40 | 0 | 49.93 | 10 |

The rotation result is close to 85 + 15 × 15 / 415 = 85.542. Simple priority explains 85 of those grants. The lottery offers an ordering defense with small incremental value here. Under verified abuse even the floor loses to uniform sampling. When bots reuse the same fresh key the floor-10 policy serves 99 good requests, and when they repeat existing debt it serves all 100. Key verification can still cost almost a full scan. After deliberate near-exhaustion every arm averages below one legitimate grant in the rotating mix. Key availability dominates scheduling.

Each arm uses independent key ranges on one preloaded ledger, with rotating execution order and common timestamps. Spare-space runs abort on unexpected fresh-key failures. Pressure runs share diminishing free space, so do not rank their small differences. The final CSV includes per-set p99 and CPU per offer. Whole-set timings include admission and classification partitioning, exclude request generation, post-decision retries and ingress queueing. In the split-arrival case the two execution times are summed. The simulation clock advances independently of wall time. Multiplying good requests by 1,000 is a simulated rate only. Real dispatch and production entropy sources need separate capacity testing.

## Competitive storage frontier

[All 59 cells](results/frontier.csv). One permit per identity, no live renewal. A 100M daily run fills 100M distinct hashed keys over one interval, probes still-live keys at its end, rotates 10M identities at matched expirations, then offers 20M extra distinct keys with time stopped. The exact arms start with 105M configured slots, plus any internal reserves. These costs use scalar checks. p99 samples one check in 128. Mean wall and owner thread CPU include the driving loop. The partial turnover is 10% at 100M and 10M, and 100% at 1M. This is a finite trace.

| 100M daily arm | B / offered key | Initial grants | Denied / 10M replacements | CPU ns / replacement | p99 ns | Pressure p99 ns |
|---|---:|---:|---:|---:|---:|---:|
| WORDS | 12.617 | 100M | 0 | 862 | 1,243 | 16,640 |
| BLOCKED | 12.618 | 100M | 0 | 888 | 1,268 | 33,150 |
| General packed | 12.735 | 100M | 72 | 1,071 | 1,555 | 1,845 |
| Primitive ring | 23.100 | 100M | 0 | 476 | 1,603 | 1,560 |
| Conservative sketch | 12.770 | 70,880,158 | 6,649,480 | 196 | 509 | 543 |

The sketch spends about 18.02 B per successfully represented key at fill. Its 200.48 ns mean wall cost per replacement includes mostly refusals. No lossless arm reached 200 ns. WORDS dominates BLOCKED on the recorded axes of this sample. Small differences in mean and churn tail need replication before a selection. Both have severe pressure tails. The primitive ring keeps a circular deadline-ordered array with chained buckets. It is an independent, deliberately narrow comparator that safely reclaims expired slots under burst one. The general packed implementation conservatively refuses some eligible replacements.

| 100M nominal interval | Packed B / offered | Packed replacements refused | Ring replacements refused |
|---|---:|---:|---:|
| 1 second | 10.667 | 73 | 0 |
| 1 minute | 11.455 | 69 | 0 |
| 1 hour | 12.210 | 75 | 0 |
| 1 day | 12.735 | 72 | 0 |

At 1M daily, general packed used 13.87 B per offer vs 23.10 for the ring, 96.79 for ConcurrentHashMap with scheduled removal and 417.23 for Bucket4j 8.14.0 with Caffeine 3.2.2. At 10M daily the packed ledger used 13.16, the ring 23.10 and the concurrent map 95.11. The map is single-owner here with a trace-specific FIFO, using keys that never renew before removal. The Bucket4j cache uses expiry after access with no size limit and can grow during pressure. The half-size LRU admitted 626,206 forbidden retries at 1M daily and is excluded. Across all arms except LRU there were zero observed violations in 170,606,583 live retry probes, including repeated probes. A probe count does not prove absence of errors.

The measured frontier minimizes calibrated bytes per offered key, fill and replacement refusals, replacement CPU and p99, pressure refusals and pressure p99 within each size and interval. This is a finite comparison on those axes. Prices and identities retained after pressure can differ. Review the raw values before choosing a point. The rotating open trace is deliberately worst-order for FIFO. Uniform and log-rank probes are denial-heavy. The latter approximates a heavy tail and is not an exact Zipf sampler. Actual deadlines use ceil(10^18 / floor(10^9 × policy rate)) ns, including binary-double conversion. The daily deadline is 86,400,552,963,539 ns.

## Evidence limits and reproduction

Linux guest with nine vCPUs reporting Xeon Platinum 8573C and about 9.7 GiB, OpenJDK 21.0.13.1, Serial GC. Separate JVMs were pinned to individual guest CPUs, with some cells running concurrently. Performance counters were unavailable. Single-run p99s can include guest descheduling and JIT effects. No production traces, network, distributed coordination, adversarial hash selection or contention measurements are implied. Retained bytes come from separate fixed 4 KiB TLAB, forced-GC runs including direct buffer usage. Fixed arrays were initialized by one insertion and dynamic maps by a full population. Memory excludes workload arrays, process RSS, queues and caller-owned metadata. Raw timing runs include a noisier heap delta. The map runs through 10M, Bucket4j and LRU through 1M. The specialized layouts are tested at their supported large daily geometry. No extrapolated timing rows.

The formal checks cover the model. Lean 4.19 checked 18 new theorems with an axiom allowlist. TLC explored 4,821 distinct states and detected all four injected faults in [Goodput](../../../formal/tla/Goodput.tla). The Java suite passed 226 tests including 11,664 allocation combinations and a 50,000-step epoch differential test. The replay verifier checks every applicable formula and fails on unexpected overshoot. Java is tested against the model. The proofs do not certify JVM bytecode, random draws, stable routing, actual clock quality or class integrity.

Run from the repository root on a Linux host with a JDK 21, Python 3, curl, taskset, the pinned Lean toolchain and a TLC jar. Use a free CPU index on the host. The runner serializes the cells by default. The benchmark injects deterministic draws for reproducibility. Production constructors use SecureRandom unless given a source. Table salts still vary per process.

```bash
export WORK=$(mktemp -d) CORE=0
bash benchmarks/analysis/frontier/run.sh
(cd formal/lean && bash ../../benchmarks/analysis/placement/axioms.sh)
bash formal/check-tlc.sh /absolute/path/to/tla2tools.jar
./gradlew :api:test :core:test
```

Read [the raw driver](Scale.java), [policy replay](Goodput.java), [headroom comparison](Headroom.java), [calibration](Footprint.java) and [aggregation checks](summarize.py). The archived runs used the JUnit console with freshly compiled API and core sources. The TLC evidence covers the new model and its negative controls. For the storage provenance compare the original baseline with the branch head under core/src/main/java. Only ReadyAdmission.java should appear.
