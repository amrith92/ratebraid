# Fixed placement experiments

Run in a full checkout from the repository root with Bash, Python 3, Linux, JDK 21, curl, Git, tar and GNU coreutils. Allow at least 6 GiB for the largest individual process. Each command launches its own JVM or sequence of JVMs. Use an idle dedicated machine for timing.

```bash
export WORK=$(mktemp -d)
driver=benchmarks/analysis/placement/run.sh
bash "$driver" setup
bash "$driver" test
export TLA_JAR=/path/to/tla2tools.jar
bash "$driver" formal
for task in compare paired scalar footprint ready ablate rolling repeat ingress resident cold small
do
  bash "$driver" "$task" || exit 1
done
```

Setup checks the Maven dependency manifest and builds the owner controls from ancestor ed108e274abaa11a5c3c56647eff68d4de2f8e64. Keep the full branch history. BASE_REV overrides that revision if reproducing with equivalent local history. Replace WORK with a new directory for each build. The scripts copy harness sources at setup and link the core and API sources. The Java launcher invokes javac directly. Test runs the core and API JUnit suites plus general limiter traffic and lane replays. Formal uses Lean 4.19.0 on PATH and TLC 2.19 with jar SHA-256 936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88. The axiom audit writes to formal/evidence in the checkout.

## Outputs

- WORK/results holds CSV summaries of experiments targeting 100M identities. The resident and ready harnesses use a warm-up allocation, so use scalar and footprint for memory. Footprint allocates the fixed arrays and one producer's four input lanes without filling them. Scalar measures retained heap and direct bytes after 100M live debits.
- Compare measures four-thread dispatch over an entire turnover. SHARED deliberately distributes by request position, while owner trials route by key. Rejected routing tests are in CPU time. Per-request samples begin after routing. A nonzero forbidden grant raises an assertion before a successful summary is emitted.
- Paired keeps two independent ledgers at 100M each. Owners take turns across matching 10,000-key ticks. Ready CPU excludes routing and generation. Both arms share the heap, hardware and worker threads. The aggregate memory of this benchmark is roughly twice the capacity of either ledger.
- Ready rotates widths across 10,000-key ticks. Each width receives 20M fresh requests. Ablate compiles the same window with speculative loads removed. Rolling generates a scalar single-step version with optional future reads. Lead 1 disables them. In each run all arms share one evolving table. The timer includes the hint at the current step. It excludes earlier work for this key. CPU includes all hints. Latency is neither amortized by batch size nor divided by the worker count.
- Repeat writes 12 fresh-JVM runs to WORK/bench/repeats. Four seeds vary the keys and salts at 5.12M live identities. Ingress reports queue drops, actual offer-to-callback latency and scheduled-to-callback latency for a single producer. Stage 0 is unpaced. Exclude its scheduled columns from comparisons.
- Cold tests the primitive reference, published core 1.0.0 and locked packed path on burst one and three. The primitive reference uses linear probing and cannot sustain unlimited churn. Its role is a fill control. Resident exercises FIXED on a full table and checks every retry deadline.
- Small runs earlier comparative fills, pressure, precision, routing, churn, cost and three-fork JMH checks of the general limiter. See WORK/small/bench and WORK/small/measured-jmh. The small driver named Rolling is the older pressure experiment. Only the one generated in WORK/bench by rolling.py tests owner hints.
- WORK/evidence holds raw model and test logs. Counterexample configurations deliberately violate named invariants. A nonzero exit from the driver indicates a mismatch or tool failure.
