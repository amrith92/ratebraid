# Full-refill comparison

This compares the previous variable-size controller with a short wait
(assist), the [new one-burst loan](../../docs/REFILL_ENTITLEMENT.md)
(reclaim), and a shared Redis Lua primary (pooled). The old controller
carries borrowed rights across refills until idle credit returns. The
replay retains its original sizing, pressure, heartbeat and wait logic.
Both distributed modes share the same wire layout and transport.

## Results

Five fresh JVM pairs, 150 measured trials and 7,132,824 decisions.
Each table cell below reports **utilization / all-decision p99 in ms**
at 5 ms spacing, taking medians across runs independently. Utilization is
grants divided by the maximum admissible total under the three budgets.

| Eligible demand | Variable | Reclaim | Redis Lua |
| --- | ---: | ---: | ---: |
| 180 vs 20 then 50 | 99.70% / 0.60 | 99.40% / 0.63 | 100% / 6.05 |
| 180 vs changing 11–49 | 99.69% / 1.28 | 98.94% / 1.80 | 100% / 4.52 |
| Steady 180/20 | 99.70% / 1.17 | 98.35% / 1.03 | 100% / 9.12 |
| Random 90/10 | 98.33% / 0.73 | 98.67% / 0.64 | 100% / 3.42 |
| Random 180/20 | 98.63% / 1.40 | 98.13% / 1.38 | 100% / 5.42 |
| Alternating 90/10 | 96.20% / 1.82 | 98.60% / 1.84 | 100% / 3.38 |
| Both saturated 100/100 | 100% / 0.65 | 100% / 0.82 | 100% / 4.28 |

Over all 10,600 bursts per method, summing min(50, eligible) over each
owner gives 758,880 protected requests. Count up to that many local grants
per owner per burst. Variable served 717,854, reclaim served 758,880 and
pooled served 746,599. Redis maximizes aggregate starts in arrival order.
It has no gateway reservation, so this metric describes a policy difference.

In the step test, the cooler owner requests 20 for 60 bursts, then 50 for
140. It missed a median 4,200 of the following 7,000 starts with variable,
zero with reclaim and 292 with pooled. Under changing demand it received
53.16%, 100% and 99.29% respectively of its eligible starts. The new
guarantee costs 0.76 percentage points of median utilization there.
For that workload the five reclaim p99 values ranged from 0.57 to 20.92 ms.
Do not infer a stable speed ranking from these timings.

| Coordination per 1,000 offers | Variable frames | Reclaim frames | Redis pipeline flushes |
| --- | ---: | ---: | ---: |
| Steady 180/20 | 0.27 | 3.59 | 32.14 |
| Changing 11–49 | 0.29 | 3.42 | 33.21 |
| Random 90/10 | 3.00 | 8.85 | 36.76 |
| Random 180/20 | 1.47 | 4.30 | 32.14 |
| Both saturated | 0.25 | 0.04 | 35.71 |

Each frame is 46 bytes sent one way. Each flush carries up to 32 EVALSHA
commands and drains replies before the next group. There are 1,000 script
executions per 1,000 offers. On steady skew, reclaim allowed a poll in
200 bursts versus zero with variable. A loan that arrives late expires.
On two-sided saturation, reclaim sent two transitions and made no moves.
The [summary](summary.csv) includes payload bytes, waits, grant p99, tail
ranges and the 1.5 ms runs. The [individual trials](forks.csv) include
trace digests. No setup, host barrier or TCP headers are in the byte counts.

## Scope and reproduction

Two gateway JVMs run on one shared unpinned 9-vCPU host with OpenJDK 21
and Redis 6.2.14 on loopback, no persistence, replication or TLS.
The local run used the existing 4c9260f core jar. Core main sources are
unchanged through e7f7c98. Each JVM has disjoint merchant and account
ownership. Every request charges a shared service (100), merchant (5)
and account (1) or none. The 128 merchants have 16 scoped accounts each.
Duplicates and sixth-account offers test narrower refusals. The pooled Lua
script uses one shared hash tag, MGET, conditional MSET and account expiry.
One wall second of TTL exceeds each measured local burst. The script and
distributed controllers share a 61-second logical full-refill grid.

A driver uses fixed scheduled deadlines and waits for both gateways
before releasing the next burst. p99 includes backlog, wake-up, processing
and peer waits. node99 starts at actual burst start. End-of-burst control
can delay the next burst. Each fork shuffles warmups and measured trials.
Random demand reverses with probability 0.2 at each transition over 240
bursts. Other cases have 200 bursts. The varying load changes every 16.
This is a compressed replay with sticky leaves. Partial refills, independent
host clocks and failover are outside this experiment.

Run from the repository root with Linux, Bash, JDK 17 or 21, Python 3.12
and redis-cli plus redis-server in REDIS_BIN. Use an unused loopback port
and a new output directory. The baseline uses two one-cell methods in a
private build copy of LocalPermitEscrow. The core implementation is untouched.

    ./gradlew :core:test --tests '*RefillEntitlementTest'
    python3 -m pip install z3-solver==4.13.4.0 cvc5==1.3.1
    python3 formal/refill/verify.py
    cd benchmarks/refill
    REDIS_BIN=/usr/bin PORT=19691 bash run.sh out
    python3 audit.py out

The replay defaults to Gradle core classes and cached SnakeYAML 2.2.
Set CORE_CP to an explicit core and SnakeYAML classpath to reuse a build.
The auditor reads each decision from the binary logs, reconstructs eligible
prefixes, verifies matching traffic and checks service, merchant and account
limits. It checks loan origin, effective cap, isolation and the pooled count
on every burst. Output includes summary.csv, forks.csv and waves.csv.

## Partial refills

[ContinuousEntitlement](../../docs/CONTINUOUS_ENTITLEMENT.md) shares
only clipped home refill. Static, each-step and batched modes have the
same home bucket. The full-refill controllers above would reset too
early on these traces. The Lua primary uses the same script with the
new earned-credit argument and no gateway reservation.

Each owner starts with 50 and earns five permits per 61 logical seconds.
The service has a burst of 100 and earns ten per step. The two narrower
limits refill fully. The partial replay uses the same gateway processes,
sticky identities, script, instrumentation and host topology as above.
We ran five JVM pairs on a shared host at 2 ms scheduled spacing. There
were 120 measured trials and 586,000 decisions. Cells give median pooled
utilization and scheduled p99 in milliseconds. See the [summary and
ranges](continuous-summary.csv) and [per-run evidence](continuous-forks.csv).

| Eligible demand | Static | Every step | Every four steps | Redis Lua |
| --- | ---: | ---: | ---: | ---: |
| Steady 18/2 | 69.14% / 3.02 | 96.12% / 11.30 | 96.70% / 9.77 | 100% / 4.74 |
| 18 vs 2 then 5 | 89.23% / 0.49 | 97.56% / 1.05 | 97.27% / 2.47 | 100% / 4.38 |
| 18 vs varying 1–5 | 79.47% / 1.05 | 97.42% / 1.44 | 96.89% / 4.18 | 100% / 8.24 |
| Random reversal 18/2 | 97.59% / 1.91 | 98.55% / 4.00 | 98.19% / 11.99 | 100% / 13.13 |
| Alternating 9/1 | 100% / 0.53 | 100% / 1.25 | 100% / 1.94 | 100% / 5.52 |
| Both busy 10/10 | 100% / 4.01 | 100% / 0.88 | 100% / 6.80 | 100% / 4.17 |

Both sharing modes preserved all 57,317 starts due under independent
private buckets across 6,200 steps each. Under steady skew batching cut
one-way messages from 199 to 49 per trial (36.85 to 9.07 per 1,000 offers).
Both sent zero messages under sustained two-sided overload. Redis uses
one script per offer, pipelined in groups up to 32. Batching reduced
messages but increased scheduled p99 under random reversals. The batched
steady-skew p99 ranged from 0.78 to 24.72 ms. Wake-up and backlog dominated
some runs, so these timings cannot establish a consistent speed ranking.

Neither sharing arm waits for credit. Each offer has at least one replay
step to arrive. At the next poll the adapter advances, drains earlier
reports, then rotates any due interval. An initial harness rotated first,
which disproportionately expired every-step offers. Those exploratory
timings are excluded. The audit checks every service decision against
the pooled envelope and the local reference, along with leaf eligibility,
one-use reports and transfer volumes.

From the repository root with the dependencies above, run

    python3 formal/refill/continuous.py
    ./gradlew :core:test --tests '*ContinuousEntitlementTest'
    cd benchmarks/refill
    PARTIAL=1 REDIS_BIN=/usr/bin bash run.sh partial-out
    python3 audit.py partial-out --continuous

Use the same command without PARTIAL and without --continuous to reproduce
the original full-refill matrix in a fresh directory.
