# Measuring the shared route lock

Use this comparison when changing how a pinned route waits for its lock in
`PermitLedger`. A batch charges the shared route and one account. Both must
have credit. The workload funds every call so a fast denial cannot improve
the result. All three suites fail on unexpected denials.

## Running the experiment

Build `./gradlew :benchmarks:jmhJar` at both revisions with the same JDK.
Copy the resulting jars outside the checkout as before.jar and after.jar.
Use the same unchanged RatebraidLimiter.java for both revisions and for the
checkout running the comparison. The timing overlay checks for identical
limiter bytecode in the two jars. It targets changes inside PermitLedger.
For changes in RatebraidLimiter itself use `--suite jmh` or `--suite paced`.

Choose eight different physical cores using `lscpu -e=CPU,CORE,SOCKET`.
The driver checks process affinity only. It uses the first four CPUs for
four workers and all eight for eight workers. Pinning the JVM to a CPU set
does not bind each worker to a particular CPU. Use a fresh output directory.

```sh
python3 benchmarks/route-wait/compare.py results before.jar after.jar 1,2,3,4,5,6,7,8
python3 benchmarks/route-wait/summarize.py results
```

The default is six paired blocks. Each block launches separate JVMs for
each case and arm. Block order alternates between before-first and
after-first. Use `--blocks 1` for a smoke test. The summarizer writes
per-block.csv and summary.csv only after validating the requested cases.
`lowerBlocks` counts pairs with a lower after value. For throughput and
Jain's fairness index a higher value is preferable. For six positive
pairs the ratio is the geometric mean of after/before and the exploratory
95% interval uses Student's t on the paired log ratios. Medians are computed
across forks. These estimates have no correction for multiple comparisons.

## Three independent measurements

1. **Uninstrumented JMH** measures throughputs and sampled latency in
   separate forks of AdmissionPathBenchmark.boundComposite. The sample
   columns count histogram observations reaching each threshold, per million.
   JMH counts completed work under continuous demand. This cannot show
   backlogs outside the caller.
2. **Lock timing** compiles a temporary copy of RatebraidLimiter with
   timestamps around the real acquisitions, joint decision and unlocks.
   Only the timing JVM loads these classes. The driver never rewrites a
   checkout or a jar. All calls are timed in a two-second observation
   after 1.5 seconds of warmup. Each worker uses its own histograms and
   counts. Instrumentation affects contention. Compare stages within this
   suite and verify any improvement with the uninstrumented suites.
3. **Paced arrivals** use the unmodified jars and eight workers. They
   schedule 250,000 and 750,000 calls/s in separate JVMs. Each worker owns
   every eighth arrival on a fixed grid, with a two-second warmup and two
   measured seconds. A late worker catches up without dropping calls. All
   scheduled calls are counted, including the final drain. The generated
   load runs inside the JVM and can be delayed by the scheduler.

### Reading timing results

Route4 and route8 use a shared pinned route and changing account keys.
Stripe8 uses eight paired callers with one hot account plus a ninth
account-only caller on the same eight CPUs, to exercise stripe conflicts.
It is a separate contention control. The background caller is excluded
from the reported pair totals.

| Field | Interval |
| --- | --- |
| routeWait | Entry to the first route acquisition through successful acquisition |
| stripeTry | First account try while holding the route |
| fallback | On a failed try, releasing the route and reacquiring both locks in rank order, including all retries |
| bothHeld | Common clock evaluation, refill, joint eligibility and both debits through entry to the unlock block |
| routeHeld | Sum of stripeTry and bothHeld. Excludes the combined fallback and unlock intervals |
| unlock | Both unlock calls, including possible waiter wake-ups |
| outside | Remaining call time, including binding, precomputation, metrics and instrumentation |

The elapsed call must equal routeWait + routeHeld + fallback + unlock +
outside. The fallback can include multiple route waits and short periods
of ownership. Its cost cannot be uniquely attributed to one lock. In the
absence of fallback, routeHeld measures the protected work before unlocking.
Wall times include any preemption. Do not add percentiles of different stages.

Raw timing rows have either of the following layouts. Worker -1 is the
aggregate histogram. Percentiles are lower bin edges, exact through 127 ns
and then 64 bins per doubling. Threshold counts use the original timestamps.

* Worker, stage, name, calls, sum in ns, p50, p99, p99.9, fallback calls
* Worker, deadline, threshold in ns, calls at or above the threshold, then
  counts where at least half the call was spent in routeWait, routeHeld,
  fallback, unlock or outside respectively

The attribution percentages divide each count by the number of calls
reaching the threshold. A mixed delay may have no dominant stage. A tie
can count twice. The Jain index measures work completed by the paired
workers during the window. It does not measure tenant fairness.

### Reading paced results

Late measures scheduled arrival to actual start, call measures actual start
to completion, and scheduled measures the full interval. The summary
subtracts requests already late at start from scheduled misses to obtain
crossedDuringCall. This counts deadlines crossed while executing, even if
only a small part of the deadline remained. All thresholds are inclusive.
Use the full scheduled result to judge the effect on a caller.
