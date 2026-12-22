# Matched admission replay

The recorded observations are for a shared virtual machine, one caller per JVM and four competing JVMs per trial on separate virtual CPUs. Timing includes host interruptions. A screen under shared load cannot assign a service capacity to a design. This is a fixed arrival schedule, with lateness carried across windows. Offers are generated from their ordinal without allocating a physical backlog. Waiting time therefore includes scheduler and replay overhead. The policy evaluates scheduled arrival time rather than time of execution.

## Repeating the experiment

Use a fresh copy without the recorded out/ and extended/ folders. Run these commands on a Linux machine with CPUs 1 through 4 available, Bash, taskset, Python 3 and a JDK 21. The original used the reconstructed jars in original-environment.txt. For a new checkout, setup.sh fetches the pinned Gradle dependencies and builds the override classes. With equivalent local core.jar and yaml.jar, use sh build.sh in place of bash setup.sh. The library classes in src/ precede the baseline jar. The compact/ directory takes priority only in the compacting variant. Production salts are random, so the tag counts will vary.

    mkdir -p out extended
    bash setup.sh
    bash trial.sh ns 64 331 tag compact quotient dense
    bash more.sh
    bash sustain.sh
    python3 analyse.py
    python3 extended.py

To audit the saved runs just execute the last two commands. The unheaded raw CSV columns are named in waves.csv and long-waves.csv. The programs check the identifying hash of each sequence, memory ceiling, sample ordering, number of waves, denominators and renewal counts. Nonzero exits from the JVM invalidate a run. Early and immediate duplicate grants abort it. The initial fill also checks every 128th initial offer when granted, outside the measured counts. Inputs are nonzero permutations of positive ordinals. The root permits 10 million starts per second with two million permits in hand. A first-time account or one returning exactly a period after its preceding offer is always eligible in the reference. Prior denials are included in both populations.

The caller warms a separate instance, fills a fresh instance in supplied time and then starts pacing using System.nanoTime. The grid trace groups timestamps into multiples of four milliseconds. Other traces use fixed spacing with a 137 ns offset. A scheduled time in the past causes an immediate call without shifting the schedule. Each wave has one million offers. A new quarter of the ordinal positions gets fresh keys each wave, rotating modulo four for the eight-wave runs. Reappearance means previously offered, even when previously refused. prior and renewed refer to previous winners in the returning portion only. new and returning count grants. Add them to get total grants. All durations are ns. End lag is the positive part of completion minus scheduled wave end. Input hashes exclude timestamps, which are determined by clock, rate and index.

Every decision is timed. Percentile bins are 1 ns below 100 µs, 1 µs below 10 ms and 1 ms above that, lower edges reported. Values from 16.999 s onwards share the last bin. Maxima and wave end lags are uncapped. The driver records scheduled arrival to completion including pacing overhead and any pending work as arrival99. Measurements omit transport, downstream execution and logging outside the loop. Probes appear only in the inclusive timeline. Isolated decision timings exclude them.

## Controls

The two tag paths use the widened IndexedOverflow experiment, with the pressure variant overriding only that class. Its sweep compacts expired entries under the stripe lock. The quotient ledger and surrounding staged limiter are the tested production sources merged in PR 49. The independent dense control adapts Extra.Dense, retains the 92% threshold, four sweep steps and backward-shift deletion, and permits a search to reuse a just-expired position. One namespace makes route bits redundant. For nanoseconds the bounded trace fits in five deadline bytes. The batch trace fits in two bytes, including the final deadline. Out-of-range writes abort. A single owner combines the service and account checks, so the dense control avoids the concurrency work of the staged arms. Each layout serves the same single caller contract.

The Java instrumentation agent counts objects reachable from the gate at construction, after fill and after the final wave. Memory includes the root, relevant directories and arrays. The workload generator, oracle, histograms, separate warmup instance and JVM allocations outside the gate are excluded. Results cannot be read as RSS. Maximum allocated graph across measured checkpoints must be at most 10,000,000 bytes. The comparison uses a common cap. Variable slot counts are intentional.

The historical/ directory contains the prior 100M tag results, both replacement studies and their drivers for inspection. These are historical snapshots, independent of the replay. The root source kit also includes quotient/ and experiment/ for prior controls.
