# Incremental escrow for route and account pairs

Use `RatebraidLimiter.builder().withIncrementalPairEscrow(8).build()` to
experiment with eight local shares of a pinned budget. A caller that can
assign work evenly may reuse a separate `newBatch(worker)` per thread.
Each batch is single-caller. Multiple callers may use the same worker slot
with different batches, but they serialize on that slot.

The builder enables integer accounting and incremental reclaim. As with
ordinary incremental escrow, pinned budgets below eight allocated permits
per worker stay scalar. Escrow starts empty and uses the limiter clock.
Only a static mandatory pair with one escrowed route and one keyed budget
uses the specialization. It computes the sketch addresses in advance,
acquires the keyed stripe before the worker slot and checks both at a common
time. A positive retry on either budget rejects. An unresolved route with
a funded account releases both guards before entering the existing global
reclaim path. That path rechecks both budgets. No local reservation survives.
Leases, alternatives, duplicate targets and other compositions retain their
generic paths. The implementation still uses locks.

## Running

From the repository root with Linux, Python 3 and JDK 21, pick eight distinct
physical cores allowed to the process. CPU affinity applies to the JVM.
The driver uses a fresh output directory. Try --blocks 1 for a smoke run.

```sh
./gradlew :benchmarks:jmhJar
python3 benchmarks/incremental-pair/run.py benchmarks/build/libs/*-jmh.jar results-pair 1,2,3,4,5,6,7,8
python3 benchmarks/incremental-pair/summarize.py results-pair
```

This standalone driver uses the JMH jar as its classpath. It times every
call including batch construction from reusable targets. It is a closed
loop with eight caller threads, one second warmup and two measured seconds.
Each configuration runs in a fresh JVM. The six blocks exercise all six
engine orders within each case. Shared uses the fixed-point shared lock.
Generic uses the same ledger with ordinary incremental escrow. Pair enables
the new specialization. Compare pair with generic to isolate the change.

| Workload | Offered work |
| --- | --- |
| Balanced | Each caller uses a distinct worker slot and changing account keys |
| Skewed | 90% of each caller's requests use slot zero, the rest rotate over the other seven slots. This tests contention on a slot, independent of account popularity |
| Bursty | Balanced callers submit for the first 4 ms of every 20 ms, then idle together. Throughput includes idle time |
| Adversarial | Seven of eight calls per thread share one abusive account. Every eighth call uses a fresh legitimate key |
| Rotating | Same mix, with fresh abusive identities too. Only tested with a limited route. Labels are invisible to enforcement |

The funded route supplies one billion permits/s with a burst of 100 million.
Legitimate denials fail a funded run. The limited route supplies 80,000/s
with an 800-permit burst. The account rate and burst are 1,000/s and 1,000
for the attack cases, otherwise 10 million/s and 100 million. No identity
classification or protected capacity lane is configured.

## Reading results

- Throughput counts all attempts, grants and legitimate grants separately.
  Each percentile covers all attempts in its population, including denials.
  The good columns include all legitimate calls. Timing excludes intentional
  idle time, queueing before invocation and network latency. Nanosecond
  histograms report lower bin edges with 64 bins per doubling above 127 ns.
  Deadline counters use original timestamps.
- Capacity utilization is measured grants divided by burst plus the integer
  refill allowed over the measured interval, including final drain. This is
  an upper bound independent of demand. Idle time and clipping can lower
  utilization even with perfect pooling. Useful utilization counts only
  legitimate grants in the numerator. The driver checks the window bound
  and escrow counters, not every possible subinterval.
- Each summary value is a median across fresh JVMs. The comparisons file
  reports how often pair was lower or higher than each control. For six
  positive observations it also gives the geometric mean of paired ratios
  and a 95% Student t interval on log ratios. These exploratory intervals
  have no multiplicity correction. Absolute throughput on a shared host is
  sensitive to scheduling. Under closed-loop load the faster implementation
  may see more requests and a different fraction of rejections.

## Verification

The pair theorems in formal/lean/RatebraidFormal.lean connect the retry
predicate to the general mandatory fold, then establish joint debit,
conservation and cap bounds given settled spendable credits and bounded
loans. IncrementalPair.tla interleaves two callers sharing a worker slot,
separate keyed stripes, independent key spending, a peer and a refill.
It exposes the gap between the two writes and the unlock before retry.
The existing Incremental and EscrowGate models check donor accounting and
exclusion separately. These abstractions assume working guards and
nonthrowing commits. They do not prove JVM memory-model refinement,
starvation freedom, real-time deadlines or protection from rotating keys.
