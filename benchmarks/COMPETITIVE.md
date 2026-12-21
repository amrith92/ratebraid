# Comparing admission implementations

Run from the repository root using Java 17 or 21. Keep each host idle and record its CPU, topology,
JVM flags, source revision and settings with the raw files. Use a new output directory per experiment.

```bash
set -euo pipefail
./gradlew :benchmarks:jmhJar
jar=$(ls benchmarks/build/libs/*-jmh.jar)
out=benchmarks/build/comparison
python3 benchmarks/competitive.py "$jar" "$out" 100000 100000 5
for threads in 1 4; do
  for mode in sample thrpt; do
    unit=ns
    if [ "$mode" = thrpt ]; then unit=s; fi
    java -jar "$jar" '.*CompetitiveBenchmark.*' -t "$threads" -bm "$mode" -tu "$unit" \
      -f 5 -wi 3 -i 5 -w 1s -r 1s -prof gc -foe true -rf json -rff "$out/$mode-$threads.json"
  done
done
```

## Shared key

Each implementation shares one key across all threads in their own JVM. One case is fully funded.
The other starts with a consumed one-per-day allowance. Each benchmark invocation checks the expected
outcome and aborts on any mismatch. Compare successful and denied costs separately, including allocation
per operation. Resilience4j refreshes periodically and serves only as a non-waiting single-key control.
The synchronized exact reference represents debt in nanoseconds. JMH sample tails measure call time
under closed-loop contention. They exclude queuing before invocation.

## Two budgets

The Python arguments after the output directory are attempts per trace, identity universe and number
of seeds starting at 42. Each process has one owner with a virtual 20,000/s clock. Every tenth offer
is legitimate and draws from a disjoint 10% of the key universe. Remaining traffic uses one hot key,
uniform draws or rotating identities. The budgets are 5,000/s with burst 500 globally and one per second
with burst one per identity. The route and identity must both pay or neither pays.

The exact map retains all successful identities. Bucket4j uses Caffeine expiry after two idle seconds,
longer than the full refill horizon. Single ownership and frozen time make preflight and consumption
atomic here. Do not use that sequence across concurrent writers. Ratebraid uses its bounded default
storage, fixed-point arithmetic and an atomic batch. No engine gets an artificial memory limit that
could discard outstanding debt.

The independent verifier updates a token balance and a per-key deadline only on actual grants. Any
forbidden grant fails the run. A legal denial can shift later grants. Compare decision hashes,
legitimate grants and total grants separately. Both exact controls must agree on each trace.
The replay measures admission opportunities, with no backend. Divide legitimateAllowed by the trace
duration in seconds (attempts / 20000) for admitted legitimate requests/s. Read p99Ns for all attempts
alongside allowedP99Ns. Both include cold calls and timer overhead. heapDelta is a noisy process-wide
live heap delta after forced collections with the gate held and released. It is unsuitable for a
bytes-per-identity claim. For allocation rates use JMH GC output. Treat traces as paired by seed and
workload. Do not pool their latency samples or compare these values with HTTP completion latency.

The runner checks input hashes independently of decisions. Seeds determine the arrivals.
Ratebraid also randomizes its internal cache and sketch salts in each JVM. Repeat the entire matrix in
fresh processes and retain all samples, including runs with conservative rejections. A fixed input
seed does not guarantee the same collision pattern. Avoid choosing the best run.

## Pinned rejection under contention

Use Java 21 and run the following commands from the root. Select four available physical cores on
the same socket for the worker JVMs. The example uses Linux CPUs 1 through 4.

```bash
./gradlew :benchmarks:jmhJar
jar=$(ls benchmarks/build/libs/*-jmh.jar)
taskset -c 1-4 python3 benchmarks/pinned_contention.py "$jar" benchmarks/build/pinned 4
taskset -c 1-4 java -jar "$jar" '.*CompetitiveRefillBenchmark.admission$' \
  -t 4 -bm thrpt -tu s -f 5 -wi 2 -i 3 -w 500ms -r 500ms -prof gc -foe true \
  -jvmArgsAppend '-Xms512m -Xmx512m -XX:+UseSerialGC' \
  -rf json -rff benchmarks/build/pinned/refill.json
```

The script rotates five engines through five blocks of fresh JVMs. Each block includes funded and
depleted outcomes for each engine, in separate processes. Sample latency and throughput run separately.
The `ratebraid` arm uses the ordinary pinned fixed-point path. The `fast` arm enables
`withPinnedRejection()`. The `atomic` arm uses the independent `Ratebraid.pinned` factory
with an internal clock and no metrics callbacks. The synchronized `exact` implementation is still available via JMH directly.
The summary prints the engine, expected outcome and medians of fork p50, p99, p99.9 in ns, attempts
per second and bytes per attempt from the throughput runs. Preserve the per-fork CSV, JSON and GC data.

A second benchmark repeatedly spends the single permit and waits for the 100 µs refill. Inspect
`allowed` and `denied` separately. This exercises certificate construction, invalidation and the
ordinary grant path. Resilience4j resets at a period boundary. Its goodput can differ from continuous
refill with a one-permit cap. No benchmark here measures downstream completion or open-loop tail latency.

For a reserved Linux machine run `bash benchmarks/pinned_matrix.sh OUTPUT CPU_LIST` at
the repository root. Supply a new output directory and eight comma-separated CPU IDs on
distinct physical cores of one socket. The first four also run the four-thread cases.
The script records topology, checks the selected cores, builds the jar, runs both matrices
and runs the HTTP trial separately. CPU affinity alone cannot establish hardware exclusivity.

The summary also prints the geometric mean atomic/control ratio and approximate 95% Student
interval over five paired log ratios. Blocks share a host and are too few to establish
independence or normality. Treat the intervals as exploratory. Lower latency and higher
throughput are favorable. Compare the refill counters separately from attempts per second.
The independent bucket uses an exact day for the depleted trial. The conservation ledger
rounds its rate down to nano-permits per second. Neither can refill within a measured fork.

## Mixed traffic and the two-budget transaction

Build the baseline JMH jar separately at `a96d0236dd507b78aedd4b808b6412c5910cc49e`.
Save it outside the working tree as `baseline.jar`. Build the candidate with
`./gradlew :benchmarks:jmhJar`. Run on an idle Linux host with eight available cores.

```bash
python3 benchmarks/run_mixed.py ../baseline.jar benchmarks/build/libs/*-jmh.jar \
  benchmarks/build/mixed 1,2,3,4,5,6,7,8
python3 benchmarks/mixed_report.py benchmarks/build/mixed > benchmarks/build/mixed.csv
```

The grant cases compare the previous and current independent schedules with the locked
fixed-point baseline. The pair cases replay the existing bound route plus changing account
benchmark on both revisions. They require every request to be granted. The mixed cases
use two shared routes, one fully funded and one depleted. Each worker shuffles a seeded
10,000-operation trace with 10%, 50% or 90% funded requests. Every outcome is checked.
This controls the decision mix independently of engine speed. For a single budget cycling
between funded and depleted states, use the refill trial above. For live offered traffic,
see the [gateway trial](../gateway/README.md#reproduce-the-local-comparison).

The report shows medians across five independent JVM forks per metric, the fork p99 range,
and paired geometric ratios with exploratory 95% intervals as above. In the grant and pair
rows the control is the previous revision. Mixed rows use the locked Ratebraid path as control.
JMH samples all outcomes together. A good denial result can mask higher grant latency.
The application harness reports successful completions separately. Record CPU placement,
JDK, both revisions and the raw data. A guest CPU set cannot establish physical exclusivity.

## Paired tail and grant-heavy comparisons

Build a JMH jar at `8a757381aebe80b2f96104269261f709588a33a6` and at
`c1c9e6fbc26e62d3022e463915f0dcc221fb82e7` (packed cells with the original lock wait),
then at the candidate with `./gradlew :benchmarks:jmhJar`. Copy all three outside the
working tree. Use a new output directory and eight distinct physical cores. Keep the
first four on one socket. Record topology, CPU IDs, JDK, jar hashes and revisions.

```bash
python3 benchmarks/contention.py forks prior.jar packed.jar candidate.jar 1,2,3,4,5,6,7,8
python3 benchmarks/contention.py forks > summary.csv
for engine in atomic bucket4j resilience4j; do
  taskset -c 1-8 java -Xms512m -Xmx512m -XX:+UseSerialGC -cp candidate.jar \
    io.ratebraid.benchmarks.ContentionBalance "$engine" > "balance-$engine.csv"
done
```

Each of six blocks runs a fresh JVM per metric and case. Adjacent blocks reverse
engine order. The script checks that all route-plus-account operations succeeded.
For the independent bucket, it tests two shared routes with 90% funded calls at
four and eight threads and a single fully funded route at eight threads. Every
independent outcome is checked. Competitors run the same single-budget operation.
Report median throughput, p50, p99, p99.9 and p99.99 across forks. Ratios are
paired geometric means with exploratory 95% Student intervals in log space.

The separate balance check uses one contended budget of 200 permits per 100 µs.
It measures raw grants over a common elapsed interval, allowing the periodic
control an additional refresh boundary. It reports the minimum and maximum
worker grants and Jain index per second. Exclude warm-up block -1. These windows
do not test every subinterval. A fast closed-loop p99 can hide slow individual
workers, so review all tails and the worker distribution together.

### Locating delays in a route and account check

[Route lock timing](route-wait/README.md) measures the initial route wait,
time with both locks held, account conflicts, and unlock cost in a diagnostic JVM.
It also runs the original jars under JMH and at fixed arrival rates. Compare
deadlines measured from scheduled arrival with deadlines measured from call
entry, especially on a shared host.

### Incremental escrow pairs

[Reproduce the three-engine experiment](incremental-pair/README.md) for
shared, generic incremental and specialized incremental admission. The
funded and limited runs separate call speed from route utilization and
legitimate goodput under contention.
