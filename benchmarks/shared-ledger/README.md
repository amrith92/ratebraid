# Shared ledger comparison

This experiment compares the parent of this change with the candidate. The
pair remains a synchronous, two-lock transaction. An initialized static ledger
can skip grant selection and the general clock update when the rate is integral,
the gap is at most a second and no rebase is due. A common observation epoch
is computed once outside the locks and recomputed if either ledger advances
the selected time. Both locks still cover both probes, both commits and all
cache maintenance. The 96-spin route wait and ordered fallback are unchanged.
There is no contention-based rejection or switch to escrow.

## Correctness boundary

* The fixed-point rate has a zero fractional part on the shortcut. Static
  grants start with zero remainder. Integral refill, saturation, denial replay
  and rebase all preserve zero. Every other refill uses advanceFixed. In
  particular, multiplying before checking the gap could overflow.
* The common timestamp is chosen after both acquisitions, including after
  fallback. A stale epoch changes observations even if no permit is lost.
  The second probe determines the decision. Both debits are hidden until
  release. A rejection may perform refill or cache maintenance and never
  commits debt. A queued caller uses the existing rollover-safe comparison.
* Synchronization.lean proves the integer identity, signed bound on the
  addition, epoch selection and two-budget debit projection. SharedPair.tla
  explores three competing pair calls and two singles with integer refill.
  It abstracts unsuccessful acquisition attempts as stuttering and includes
  mutations for early unlock, stale epoch and debit on rejection. These are
  arithmetic and transition-model results. They do not establish JVM
  scheduling properties, liveness, or machine-code refinement.
* SharedPairTest compares the general refill, duplicate-target reference,
  observation counters, empty start, fractional fallback and concurrent
  singles, pairs and triples. The concurrent test drains residual capacity
  independently and reconciles it against returned outcomes.

## Reproduction

Use two clean worktrees with Java 21, one for each revision. In each run
`bash gradlew :benchmarks:jmhJar`. From a new directory, with BASE and FAST
set to the respective absolute paths, run

```bash
cp "$BASE"/benchmarks/build/libs/*-jmh.jar base.jar
cp "$FAST"/benchmarks/build/libs/*-jmh.jar fast.jar
javac -proc:none -cp base.jar -d classes "$FAST/benchmarks/shared-ledger/LedgerTrial.java"
python3 "$BASE/benchmarks/route-wait/instrument.py" base.jar diag-base
python3 "$FAST/benchmarks/route-wait/instrument.py" fast.jar diag-fast
python3 "$FAST/benchmarks/shared-ledger/run.py" forks "$CPUS" 6
```

CPUS is a comma-separated list of eight allowed CPU IDs, one per physical
core on dedicated hosts. The JVM uses the first four or all eight. Record
socket topology, Java version and governor. A JVM affinity mask permits
migration within that mask. Each block randomizes case order and reverses
the order of the two revisions relative to the previous block.

Each uninstrumented fork warms for one second and measures two. Closed-loop
funded calls use distinct accounts and must all pass. Limited cases have an
80,000/s route with an 800-permit burst. Balanced uses a fresh key per call,
skewed reuses one key 90% of the time, and bursty runs four milliseconds per
20 ms period. Adversarial and rotating cases label seven of eight calls as
abusive, using either one account or fresh accounts. Each account in those
cases has a 1,000/s rate and a 1,000-permit burst. Fixed arrival runs process
all due requests through drain, including late starts. Their scheduled
latencies include backlog. Counts of successful legitimate requests and
per-worker progress are recorded separately.

Percentiles are lower edges of logarithmic buckets (less than 1.57% relative
width above 127 ns). Missing subsets use -1. Utilization is grants divided
by the burst-plus-refill upper bound over the elapsed window including drain.
It is not a measure of fairness or available demand. Diagnostic JVMs use the
matching source overlay only and report lock stages separately. Compare
paired forks, not pooled requests. Timing measurements include descheduling.
