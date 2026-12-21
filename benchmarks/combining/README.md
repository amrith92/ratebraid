# Bounded combining and socket placement

This directory contains a benchmark-only patch against the shared ledger at
5968cc5. It leaves the shipping limiter unchanged. Compare three separately
compiled copies of the same source with the same dependencies.

* **base** keeps the existing 96-spin pair acquisition policy.
* **spin** uses 16 spins and the same blocking fallback.
* **combine** starts with the 16-spin policy. After contention a caller can
  publish its precomputed pair in one of two route-local slots. After 256
  spin hints or a free route, it attempts to withdraw. A successful withdrawal
  uses ordered acquisition. A lost withdrawal waits for the helper's reply.
  The helper tries the key once. A busy stripe gets an explicit fallback
  before any decision. Full slots also fall back. No contention denial is added.

The route owner commits its own pair and releases that stripe. It then visits
each slot once under the route lock. This bounds a tenure at three decisions.
Each is a separate joint transaction with its own effective time. Successful
exchange takes the current publication, never a previously peeked reference.
A volatile terminal answer is the helper's final access to that submission.
That permits immediate batch reuse. The issuer records telemetry once and
clears its workspace. A helper exception is delivered to its issuer without
executing the transaction again.

This is blocking. A paused helper can delay a claimed call. There is no time
bound on scheduling, the underlying lock or a virtual-clock rebase. Neither
a full slot nor a spin limit establishes that a claimed request is safe to
execute again. Only mandatory static pinned/keyed pairs use the experiment.

## Reproduction

Use Linux, a JDK 21 installation with JAVA_HOME set, gcc, Python 3.10+ and
a clean checkout containing this study. No cloud credentials are needed.
Run these commands at the repository root.

```bash
bash benchmarks/combining/validate.sh
bash gradlew :benchmarks:jmhJar
mkdir payload
cp benchmarks/build/libs/*-jmh.jar payload/base.jar
python3 benchmarks/combining/build.py payload
cp benchmarks/combining/{matrix,audit}.py payload/
gcc -O2 -Wall -Werror -fPIC -shared -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    benchmarks/combining/affinity.c -o payload/libaffinity.so
cd payload
lscpu -p=CPU,CORE,SOCKET > topology.csv
python3 matrix.py forks dedicated 6
python3 audit.py forks dedicated 6
```

Dedicated mode needs two six-core sockets. Each worker binds to one
physical core before the start barrier and verifies its affinity. The JVM
also receives a process CPU mask. In one-socket runs the chosen socket
alternates. Split runs use half of the workers on each socket. CPU sets
rotate over blocks, and revisions receive identical masks within a block.
The six blocks use all six arm permutations for each case. The matrix has
34 cases per arm and block. Guest mode uses logical CPUs starting at 1,
makes no socket claims and serves only as a local screen.

One warmup second precedes two measured seconds per JVM. The previous
[shared-ledger study](../shared-ledger/README.md) defines the limited traffic
and percentile buckets. The writer case dedicates the last worker to a
single shared account, leaving N−1 pair workers. Writer counts are separate.
Fixed arrivals are processed through drain. Clock time includes preemption.

Timing and diagnostic JVMs are separate. A diagnostic tenure begins with
the first direct pair decision after acquiring both locks. It may include
two helped decisions. Changes count successive decision-bearing owners,
including which ones cross sockets. They exclude empty acquisition attempts
and do not directly measure cache-line transfers. Each fork checks caller
counts and quota envelopes, and diagnostics reconcile every direct or
assisted decision. Ratios use matched blocks. A reference prefixed by
`one-` gives the within-arm split versus single socket comparison.

The Combining TLA+ model projects a reusable slot with cancellation, exchange,
busy fallback, competing single-budget spends and response delivery. It checks
safety under interleaving, with three deliberate mutations. Lean checks
conservation and the work bound for arbitrary sweep lengths given valid
per-visit debits and exclusive execution. The models do not verify the Java
memory model, bytecode or liveness. The disposable Java test exercises both
route and account writers, reuse across two routes, duplicate targets,
per-thread telemetry and independent residual drains.

The additional CombiningSweep model covers the full two-slot scan with three
callers, four logical operations (one immediately reused batch), two accounts
and single-budget writers. A successful route debit creates an outstanding
account debit until the key store completes. Both locks protect the outstanding
debit, and the reply can only become visible after that store. The model also
checks the three-decision bound. Mutations exchange the stale peek, expose the
answer before the account store or restart the scan after each decision.
This model uses fixed finite credits. SharedPair separately checks time
advancement. Failed or retried physical lock acquisitions are abstracted.
