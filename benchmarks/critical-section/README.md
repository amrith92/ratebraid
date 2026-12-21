# Pair lock duration and open-loop validation

This is a benchmark overlay on 9c9e5f7. It changes no shipping defaults. Apply split.patch only in a disposable checkout. The theoretical result justifies an experiment, not a latency guarantee.

## Conditions checked before implementation

For a single work-conserving serial resource and fixed service order, let W be unfinished work before an arrival, H the effective serial service and A the next interarrival gap. The recurrence is W′ = max(0, W + H − A). The Lean lemma prefixWait proves by induction that shortening every effective hold cannot increase waiting on any matched prefix. Effective service must include handoff, blocked acquisition while holding the resource and descheduling. For a work envelope with burst B and credit C, charging at least H before replenishing by A preserves W + C ≤ B and gives W + H ≤ B. Ratebraid limits granted permits. It does not enforce that envelope on incoming CPU work.

Moving M from the serial region to the key-only region saves serial time only when additional overhead and the change in pauses fit inside M. Completion improves only if the reduction in waiting pays for any additional work. A paused owner can cause arbitrarily large delay even if intrinsic service falls. A nonfair JVM lock can change service order. A second guard, cache coherence and contention between callers on a single stripe can invalidate a comparison of service traces. There is no theorem here bounding JVM p99 or attributing prior stalls to the scheduler.

The split keeps exact or conservative overflow debt and the route debit **inside both guards**. The keyed stripe remains exclusive through the observation update and any periodic pressure sweep. No thread acquires another route while finishing. A synchronous escrow miss still releases both guards and rechecks on the donor path. Append-time compaction, clock advancement and rebasing stay in the joint region. One delayed periodic sweep can change placement or conservative denials. The model deliberately permits different fidelity.

PairTail explores two key guards sharing one serial guard and one exact slot. Time can advance once per key. Pending counts are hidden from key readers until finish. The 581-state check catches early key access, skipped spill, lost observation and retirement of live debt. Lean checks the waiting recurrence, an arrival-envelope invariant, the pause counterexample, observation accounting and safe retirement. These abstract models do not prove Java refinement, fairness or recovery rates. The existing pair, donor and page protocols remain prerequisites.

## Measurement

Use four distinct physical cores from one socket for workers, reserving additional CPUs for JVM support. A worker uses an absolute schedule and processes late offers in order without shedding. Every tenth nonresident offer repeats the preceding key. The 32/s account with burst one recovers in 31.25 ms. Late retries can legitimately succeed. The funded route is intentionally generous. Resident traffic cycles through 4,096 funded accounts. Skew selects opposite halves of the stripe hash in successive halves of a trace. Burst compresses each 8 ms interval into the first 2 ms. The four modes of storage and code are fixed or adaptive pages crossed with baseline or split. The escrow2 case pairs callers on two worker locks out of four, exercising worker contention and the slower donor path.

Each uninstrumented cell has eight matched fresh-JVM blocks of 256,000 calls with six 64,000-call unpaced warmups. The order rotates 0,1,3,2. Hash salts remain independently random. Quantiles use nearest rank in ns. Queue is scheduled arrival to actual start, service covers batch construction through return, total is scheduled arrival to return. Granted and denied are conditional total latencies. grant100 counts grants within 100 µs of scheduled arrival. Report this count and all grants alongside tails. A request can succeed after waiting for refill. Cumulative CPU time, runnable delay and scheduler slices come from each worker's Linux schedstat interval, including the initial alignment wait. Negative values mean unavailable. Zero runnable delay may mean disabled kernel accounting.

Two separate diagnostic blocks measure wait to acquire both shared locks (including retry) and time with both held to the first unlock, or wait and hold for the first local escrow worker attempt. They omit time already holding the first guard during the second acquisition and donor fallback. Timing probes perturb the path. The acquisition interval is not pure blocked time. Never add marginal quantiles. Compare changes within a pass. Assess counters in separate JVMs, never as per-request stall attribution.

## Reproduction

From this checkout on Linux with a JDK 21, gcc and Python 3, choose a new absolute directory outside the repository. Replace CPU IDs with available physical cores. In a separate disposable checkout apply the patch with git apply and run the core suite before measuring.

```sh
d=$(mktemp -d)
a=benchmarks/critical-section
bash gradlew :benchmarks:jmhJar
cp benchmarks/build/libs/*-jmh.jar "$d/base.jar"
python3 "$a/build.py" "$d"
cp "$a"/{study.py,pin.c} "$d/"
cd "$d"
gcc -O2 -Wall -Werror -shared -fPIC -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" pin.c -o libpin.so
python3 study.py smoke smoke 1,2,3,4
python3 study.py run results 1,2,3,4
```

A favorable result requires lower scheduled grant and all-offer tails without lower timely grants or systematic admission loss. Compare per-block differences, report counterexamples, and preserve a separate baseline for each storage mode. No default change follows from isolated improvements.
