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

## Certified route exhaustion

Use `withCertifiedPairEscrow(8)` to opt in. A mandatory composition may
return the first live escrow retry before taking any ledger, worker or
coordinator lock. The returned duration is a lower bound for that one
budget. Other budgets can require longer waits. The early path skips
keyed probes, so keyed observations and estimates can differ. It counts
one offered request and one cached denial. A sampling flush uses tryLock.
The guarantee concerns the admission decision, not callbacks or every
JVM operation. Successful admission retains both guards.

Only static escrow publishes these certificates. The shortcut skips
alternative and lane batches, and waits for the common epoch when keyed
budgets start empty. The coordinator also rechecks a deadline after
queueing. The existing builder and all defaults retain their behavior.

### Why an early rejection is safe

A new route starts empty. Otherwise publish only after visiting every
worker, on a shortage or after an irrevocable debit. Let U = 10^9, C
be the sum of **pre-loan** balances in nano-permits, F the sum of all
fractional remainders and D the committed debit (zero or U). A loan later
refunded is already counted. A partially drained final donor contributes
its whole balance. At scan start s the conservative scaled gap is

    gap = (U - (C - D)) * U - F

Skip publication when C - D >= U, the gap is nonpositive, or rate R is
zero. Otherwise publish s + 1 + floor((gap - 1) / R). The multiplication
is at most 10^18. Each sampled cell is settled through at least s. Until
a later read at t, aggregate new credit is at most (t-s)R in these units.
Transfers conserve credit. Ownership decreases precede increases and
the cutoff fences the old rates. Clipping and other spends only reduce
the bound. A positive signed deadline difference proves less than one
permit is available. Read the deadline before sampling the same monotonic
clock. Equality requires normal admission. As elsewhere, elapsed time
must be representable as a signed nanosecond difference.

Prefetch is bounded by recent successful demand in the borrower's existing
100 ms sample, its cap and 16 permits. A donor with at least a permit
left after lending moves to the front of the next scan by that borrower.
The writer freezes this swap through refund and redistribution. A bad
hint can increase work but cannot exclude a donor or change the debit.

### Synchronization work

For a route and keyed account, let p = workers minus one. Count borrower
and peer drains, including repeat visits. A writer visits the borrower
once. The prefix plus evidence suffix costs at most p. Restoring loans
costs at most p. A redistribution replaces restoration with at most two
passes. Thus a writer costs at most 1+2p visits, or 1+3p with redistribution.
A queued certificate hit costs one. Local and early decisions cost zero.

For a single route in an interval of T ns, select failed sweeps that
publish a delay of at least d > 0 ns. Serialized rechecking separates
their starts by at least d, so at most 1+floor(T/d) occur. During a
grant-free interval starting at the first such sweep, if **all** sweeps
qualify and at most c other callers are past their local check at each
publication, visits are bounded by

    (1 + floor(T/d)) * (1 + 2p + c)

For a mixed interval add the ordinary sweep charge for every successful
or exceptional scan, p extra per redistribution, and one per queued
reread instead of assuming a fixed queue size. Short or unprovable gaps
remain possible. No unconditional sublinear bound, fairness or wall-time
limit follows. These bounds exclude local locks, monitoring, configuration
and multiple escrow budgets per transaction.

The new lemmas in formal/lean/Synchronization.lean prove arithmetic and
trace bounds under the stated assumptions. Exhaustion.tla checks a bounded
two-cell abstraction with delayed reads, refill, refunds and peer spending.
Three mutations lose a peer, drop fractions or include the deadline.
These checks complement the pair and incremental models. The mapping to
Java is reviewed and tested, without a machine-checked JVM refinement.

### Reproduce the overload comparison

```sh
python3 benchmarks/incremental-pair/run.py benchmarks/build/libs/*-jmh.jar overload 1,2,3,4,5,6,7,8 --overload
python3 benchmarks/incremental-pair/summarize.py overload
```

The two engines alternate order each block. This adds a scarce 1,000/s
route with burst 800 and retains a funded balanced control. Comparisons
divide certified by pair. Grant percentiles cover successful calls only.
Cached counts also include denials served under a local lock. Visits per
second and per grant help distinguish lower synchronization work from a
larger denominator of cheap denials.
