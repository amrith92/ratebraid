# Reproduce the block experiment

Use a Linux VM with at least two allowed CPUs, JDK 21, Python 3.10+,
taskset, systemd and cgroup v2. From the repository root run

```sh
./gradlew :benchmarks:jmhJar
JAR=$(find "$PWD/benchmarks/build/libs" -name '*-jmh.jar' -print -quit)
mkdir -p study/probes
javac -cp "$JAR" -d study/probes benchmarks/block-study/Block{Audit,Edge}.java
java -cp "study/probes:$JAR" io.ratebraid.core.BlockAudit > study/audit.csv
java -cp "study/probes:$JAR" BlockEdge > study/edge.csv
python3 benchmarks/block-study/run.py "$JAR" study/pace
```

Only quota runs require noninteractive sudo for a transient systemd service.
The JVM runs as the caller. Use `--modes normal,rival` to omit quota.
Run the separate memory and recovery replay with the footprint agent
described in [the shared pool guide](../SHARED-POOL.md).

```sh
python3 benchmarks/shared-pool-matrix.py "$JAR" "$AGENT" study/recovery \
  --engines grouped,blocks --shapes frontier,frontier-heavy,sustained \
  --seeds 501,502,503,504,505
```

## Scheduled workload

The two workers share two allowed logical CPUs, a root, six routes,
device and tenant budgets. Every request checks four constraints.
One of every 16 requests repeats the previous identity on that worker.
Offers alternate between workers every 10 µs. The policy clock advances
100 µs per offer, with clamping if the workers arrive out of order.
This accelerates virtual time tenfold. No worker discards late work or
resets its schedule to hide a backlog. Each worker busy-waits between
offers, including in the clock-only control. This consumes quota even
when the limiter is idle. Rival adds a third runnable thread. Quota
caps the whole JVM at 120 ms of CPU per 100 ms period.

Each JVM drains two 160,000-offer training passes and uses a fresh gate
for the final 320,000 offers. Four 320 ms warm-up windows precede six
measurement windows on one schedule. The last pass spans 32 s of
policy time, so full 64 s recovery is assessed separately. Both grant
and refusal times count. These are in-process observations without a
network stack or application work. Seeds fix offers, not private salts
or thread order.

## Output

Raw binary files contain two worker-major runs of 96,000 records each.
Big-endian format `>6qB` stores planned time, entry, completion, thread
CPU, acquisition, locked section and a grant byte. Times are nanoseconds.
The primary runs omit probes. The final diagnostic pair per mode uses
a temporary instrumented copy of the limiter. Thread CPU includes some
probe overhead. Acquisition includes retries and descheduling. Hold spans
the interval after acquisition until just before release. A wall/CPU
difference can include scheduler delay or blocking. These categories
overlap. Do not add their percentiles.

In windows.csv, window -1 recalculates percentiles over an entire fork.
Windows 0 through 5 group calls by due time. Each quantile uses nearest
rank. Debt counts measured calls due before a window ends that have yet
to complete then. The pre95 column counts the slowest 0.1% by total
time where at least 95% elapsed before entry. Majority fields count
the slowest 0.1% by service time where the named interval took at least
half of service. Event fields use monotonic JVM log timestamps. GC and
safepoint durations are reconstructed backwards from log timestamps.
JIT entries are points, so overlap is suggestive and cannot establish
causality or exclude compilation stalls. Quota counters span the whole
JVM including training and output. The SHA-256 identifies each raw file.

The optional offline check needs NumPy. It verifies raw hashes and
recomputes how much delay was already present at the preceding completion.

```sh
python3 benchmarks/block-study/gaps.py study/pace/raw study/pace/windows.csv > study/gaps.csv
```

For each worker, backlog is the previous completion minus the current
due time, floored at zero. The first observed call has unknown prior
history and is assigned zero. The backlog95 column counts requests in
the slowest 0.1% by total where backlog accounts for at least 95%.
Gaps are intervals between any two consecutive entry or completion
timestamps from either worker. They include time inside the limiter.
There are no scheduler tracepoints here. The lowCPU columns intersect
the slowest 0.1% of service with less than 50% thread CPU and, where
specified, majority lock acquisition or locked work.

```sh
python3 benchmarks/block-study/stalls.py study/pace/raw study/pace/windows.csv > study/stalls.csv
python3 benchmarks/block-study/run.py "$JAR" study/compiler --jit-study
```

The stall report selects all service times over 1 ms. A blocking JIT
message has a standalone b marker. One compilation may overlap several
calls. The compiler control uses the same two CPUs without a rival or
a quota. It shuffles paired grouped and block trials across four cases
per seed. The short and full training passes have 160,000 and 320,000
offers per pass, respectively. Batch requests synchronous compilation
with -Xbatch. Default allows background compilation. Other JVM settings
remain fixed, including Serial GC. The analysis scripts accept either
run directory. Compare window -1 across independent JVMs. Do not treat
the six consecutive windows as independent samples.
