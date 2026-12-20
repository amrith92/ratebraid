# Fixed placement experiments

See the [single-home ROUTED results](route-results/report.md) for the reversible route directory. After setup run `bash "$driver" route` for two 100M paired turnovers, two queue runs, three footprint trials and a five-turnover trace on stripe zero. Set FULL_SCAN=1 to measure the previous full reserve scan at revision 4772435b6d623bc8f6de16d8686ccefe2003b7ce. Set ROUTE_CPUS and INGRESS_CPUS to allowed CPU lists (default 4–8). Audit the recorded CSVs with `python3 benchmarks/analysis/placement/profile/check_route.py benchmarks/analysis/placement/route-results`.

See the [BLOCKED layout results](block-results/report.md) for aligned FIFO deadlines and the 100M WORDS control. After setup, run `bash "$driver" block`. Set BLOCK_CPUS for taskset and BLOCK_SEEDS for a space-separated list of positive integer seeds. Defaults are CPUs 4-8 and seeds 4 and 17. The separate instrumented replay always uses stripe zero of seed 4. Validate the checked-in CSVs with `python3 benchmarks/analysis/placement/profile/check_block.py benchmarks/analysis/placement/block-results`.

See the [three-request results](three-results/report.md) for the specialized WORDS path and scalar fallback.

See the [100M staged admission results](staged-results/report.md) for ordered multi-request execution.

See the [independently writable WORDS results](word-results/report.md) for the 64-bit and 16-bit payload experiment. Read the [100M paired revision results and profiling limits](profile/results/measurements.md). The earlier layout comparison remains in [results.md](results.md).

Run in a full checkout from the repository root with Bash, Python 3, Linux, JDK 21, curl, Git, tar and GNU coreutils. Allow at least 6 GiB for the largest individual process. Each command launches its own JVM or sequence of JVMs. Use an idle dedicated machine for timing.

```bash
export WORK=$(mktemp -d)
driver=benchmarks/analysis/placement/run.sh
bash "$driver" setup
bash "$driver" test
export TLA_JAR=/path/to/tla2tools.jar
python3 -m pip install z3-solver==4.13.3.0
bash "$driver" formal
for task in probe pair replicate repeat-pairs perf jfr access compare paired scalar footprint ready ablate rolling repeat ingress resident cold small
do
  bash "$driver" "$task" || exit 1
done
```

Setup checks the Maven dependency manifest and builds the owner controls from ancestor 6d05b06f14734e57ba957df0b76b852c99853bca. Keep the full branch history. BASE_REV overrides that revision if reproducing with equivalent local history. Replace WORK with a new directory for each build. The scripts copy harness sources at setup and link the core and API sources. The Java launcher invokes javac directly. Test runs the core and API JUnit suites plus general limiter traffic and lane replays. Formal uses Lean 4.19.0 on PATH and TLC 2.19 with jar SHA-256 936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88. The axiom audit writes to formal/evidence in the checkout.

## Profiling the owner path

Use Linux x86-64, GCC and taskset for the profiling commands. Set CHASE_CPU, PERF_CPUS, JFR_CPUS, COUNT_CPUS and PAIR_CPUS to allowed CPU lists if the defaults 7, 2-3, 0-1, 2-3 and 4-8 are unsuitable. Pinning constrains scheduling in the guest. It gives no control over physical CPU placement.

- The probe command checks Linux perf event availability and compares one, two, four and eight independent chains of randomly linked 64-byte lines. Each trial has 4,194,304 loads. The first pass is discarded. TSC ticks are elapsed reference ticks. Actual core cycles require hardware counters.
- The perf command uses the owner thread to open user-space events via perf_event_open. Measurements begin after fill and cover the turnover, input generation, probes and ten sample sorts. Counter opening and closing run outside the inner loop. Missing or unscheduled rows in profile/{base,slide}/events.csv are unavailable. Scale multiplexed event totals by enabled time divided by running time. The script builds a Linux-only diagnostics library outside the Java artifact.
- The access command instruments source operations in a separate single-threaded build. Inspect profile/{base,slide}/access.csv. A header read counts one 64-bit field accessor call. Header writes count long stores and byteStores counts extra tag stores. The fused store overwrites at least two words and reads two neighbours. The instrumented run is unsuitable for timing.
- The jfr command collects ExecutionSample every 2 ms during turnover. The hot.csv summary groups observations by the innermost Ratebraid core frame and source line. JIT attribution and sampled safepoints limit line-level interpretation.
- The pair command uses the preceding FIXED sources from the base revision with three class names changed for coexistence in the same JVM. It compares them with the current owner code, alternating order each tick. See WORK/results/twins.csv. The replicate command uses seed 17, changes the salts and reverses the starting order at 100M. Repeat-pairs repeats the comparison at 5.12M for seeds 11 through 14. The earlier paired command still compares PRIMARY with FIXED. The compare command uses prior binaries for the three control layouts.
- Recorded results.md and recorded/ describe the earlier experiment at the baseline revision. New trials use the same daily burst-one policy. These commands can take tens of minutes.

## Outputs

- WORK/results holds CSV summaries of experiments targeting 100M identities. The resident and ready harnesses use a warm-up allocation, so use scalar and footprint for memory. Footprint allocates the fixed arrays and one producer's four input lanes without filling them. Scalar measures retained heap and direct bytes after 100M live debits.
- Compare measures four-thread dispatch over an entire turnover. SHARED deliberately distributes by request position, while owner trials route by key. Rejected routing tests are in CPU time. Per-request samples begin after routing. A nonzero forbidden grant raises an assertion before a successful summary is emitted.
- Paired keeps two independent ledgers at 100M each. Owners take turns across matching 10,000-key ticks. Ready CPU excludes routing and generation. Both arms share the heap, hardware and worker threads. The aggregate memory of this benchmark is roughly twice the capacity of either ledger.
- Ready rotates widths across 10,000-key ticks. Each width receives 20M fresh requests. Ablate compiles the same window with speculative loads removed. Rolling generates a scalar single-step version with optional future reads. Lead 1 disables them. In each run all arms share one evolving table. The timer includes the hint at the current step. It excludes earlier work for this key. CPU includes all hints. Latency is neither amortized by batch size nor divided by the worker count.
- Repeat writes 12 fresh-JVM runs to WORK/bench/repeats. Four seeds vary the keys and salts at 5.12M live identities. Ingress reports queue drops, actual offer-to-callback latency and scheduled-to-callback latency for a single producer. Stage 0 is unpaced. Exclude its scheduled columns from comparisons.
- Cold tests the primitive reference, published core 1.0.0 and locked packed path on burst one and three. The primitive reference uses linear probing and cannot sustain unlimited churn. Its role is a fill control. Resident exercises FIXED on a full table and checks every retry deadline.
- Small runs earlier comparative fills, pressure, precision, routing, churn, cost and three-fork JMH checks of the general limiter. See WORK/small/bench and WORK/small/measured-jmh. The small driver named Rolling is the older pressure experiment. Only the one generated in WORK/bench by rolling.py tests owner hints.
- WORK/evidence holds raw model and test logs. Counterexample configurations deliberately violate named invariants. A nonzero exit from the driver indicates a mismatch or tool failure.

## Instructive on the 100M ledger

Use a trusted Linux x86-64 [Instructive 0.1.7 distribution](https://github.com/richardstartin/instructive/releases/tag/v0.1.7) with tarball SHA-256 `a51be031a21e4146cb6bd6d506bba94511a7993cf07ca0609848efa9bdf2cced`. The native agent is optional. This experiment starts its own synthetic JVM. The separate JMH escrow profiler and the product have no dependency on this task.

After setup, run the commands below from the repository root with the same WORK and driver variables. Set INSTRUCTION_CPUS to an allowed CPU list. The early experiment needs full Git history through d6bbf5e. When using the patch alone, set EARLY_REV to the local commit containing the equivalent updated core. Use a new WORK directory for each set of recordings.

```bash
export INSTRUCTIVE_DIST=/absolute/path/to/instructive-0.1.7
export INSTRUCTION_CPUS=2,3
INSTRUCTION_OUT=profile/old-code INSTRUCTION_CLASSES=bench/base bash "$driver" instructions
INSTRUCTION_OUT=profile/slide-code bash "$driver" instructions
bash "$driver" early
INSTRUCTION_OUT=profile/early-code INSTRUCTION_CLASSES=profile/early:bench/classes bash "$driver" instructions
bash "$driver" retain
INSTRUCTION_OUT=profile/retain-code INSTRUCTION_CLASSES=profile/retain:bench/classes bash "$driver" instructions
```

Each instructions task generates a copy of Measured, resets the sampler after filling the ledger and records a full turnover. It stops before capture, final sorting and output. Ten intermediate window sorts are in the sample window. Inspect churn.rec, hotspots.txt, rank-*.txt and pcs.csv under WORK/INSTRUCTION_OUT. The CLI decodes the top three compilations with instruction bytes. The validator checks each listing for positive samples. The compact table reports the top eight sampled program counters per compilation with both method and recording denominators. Inlined code can appear under the calling method. Inspect nearby instructions before interpreting an offset. Modeled instruction costs and IPC are estimates.

The early task runs a separate, uninstrumented four-owner pair on identical input. It compares d6bbf5e against an experimental copy with an opaque read of each newly preferred candidate's first packed word. A later candidate may supersede it. The read issues no debit, affects no route and supplies no input to the commit. It can add work. The class override exists only in WORK/profile/early. The output is WORK/profile/early/paired.csv. Repeating a run requires a fresh output directory so earlier recordings cannot be silently replaced.

The retain task uses the provisional word in a fresh insertion when the base remains unchanged. It rereads the word after an origin change or renewal. Both builds recompute which candidate wins, and both check all required routes before a grant. Only the first packed word is cached. This removes the optimization opportunity that let the compiler drop an unused read. Inspect the JIT listing from your own run. This experiment requires single-owner isolation and one additional long of plan scratch. Compare the uninstrumented timings within each paired.csv, since different processes face different levels of contention.

## Independently writable payloads

After setup, use the commands below on a full checkout. The reference is 1730aa04e3ea0cd23aa8bbcff97e5891b15327eb. Set WORDS_BASE to the local equivalent if applying a patch offline. For the constrained ingress variant set INGRESS_CPUS=0-3. Run it in a separate WORK directory to preserve the full-CPU results. Override PAIR_CPUS, SCALAR_CPUS, INGRESS_CPUS and INSTRUCTION_CPUS with allowed CPUs on the host.

```bash
bash "$driver" words
INSTRUCTION_LAYOUT=WORDS INSTRUCTION_OUT=results/words/instructions bash "$driver" instructions
```

The first command executes prepare, pair 4, pair 17, measure, resident and ingress in order. Run individual steps with e.g. `bash "$driver" words pair 17` after `bash "$driver" words prepare`. Prepared classes live in WORK/words-pair. The reference ledger is compiled with distinct class names for same-process trials. Both arms use the same routed keys, clocks and salts. Each tick swaps the first arm. The two seeds start with opposite arm order. Outputs are under WORK/results/words. The second command needs the optional distribution configured above.

Use the test and formal tasks for the new regression tests and the full logical checks. The measured [results](word-results/report.md) include timing and model limitations.

## PIPELINED versus the preceding WORDS revision

Use a new WORK, following the setup instructions above. The prior implementation is e5cc2e138e34c39d88a7897abd2a6ff6208eaeb6. Set PIPELINE_BASE only when substituting a local equivalent. Run on an idle host. Each 105M-slot PIPELINED instance needs approximately 1.26 GB of direct buffers, plus Java heap. The paired task holds two complete ledgers simultaneously. Configure PAIR_CPUS, SCALAR_CPUS, INGRESS_CPUS, COUNT_CPUS and INSTRUCTION_CPUS for the host.

```bash
bash "$driver" pipeline
INSTRUCTION_LAYOUT=PIPELINED INSTRUCTION_OUT=results/pipeline/instructions bash "$driver" instructions
```

The second command uses the optional Instructive distribution described above. To run a subset, start with `bash "$driver" pipeline prepare` instead of the first command. The following subcommands use the prepared WORK.

| Subcommand | Measurement |
| --- | --- |
| `pipeline pair 4` and `pipeline pair 17` | Original WORDS versus PIPELINED, identical routing and keys within each pair |
| `pipeline repeat 17` | Repeat the pair on an idle host, saving output under isolated/ |
| `pipeline measure` | Allocations and all six uninstrumented scalar runs |
| `pipeline scalar combined` | One scalar run. Other choices are words, overlap, colocated, centered and guarded |
| `pipeline counts` | Source counters on the combined and guarded paths, reset after priming |
| `pipeline resident` | Exact denials and due renewals on a populated ledger |
| `pipeline ingress` | Queued callback delivery, backpressure and recovery |

The harness uses temporary class overrides for four diagnostics. The overlap and colocated builds disable one optimization each. Centered uses 40-byte blocks. Guarded reads after both primary homes when the broad route summary is nonempty and a slide cannot occur. These diagnostic variants are absent from the public enum. They each run in a separate JVM. Counts are logical operations. Use the uninstrumented runs for timing. See [results and limitations](pipeline-results/report.md).

## Staging work across requests

After setup in a fresh WORK directory, run `bash "$driver" staged`. The driver compiles a dedicated WORDS footprint control. It runs a width sweep, three independently filled ledgers on identical requests, two queue configurations, a repeat sweep and an additional queue control. It also computes how often the same stripe occurs twice in a ready window. Allow at least 6 GiB of available memory. Override OWNER_CPUS, INGRESS_CPUS and MEMORY_CPUS for taskset on your host. The default CPU lists are 4-8, 0-8 and 2,3. Run on an otherwise idle host.

`python3 profile/check_staged.py staged-results` from this directory checks the committed CSVs. For a fresh run the driver checks the results under `$WORK/results/staged`. Replay timing includes callbacks. Only the queue benchmark includes inter-thread waiting. Keep each trial separate.

## Three ready requests

After setup, invoke `bash "$driver" three` with Linux taskset, a JDK 21 HotSpot JVM with allocation accounting and at least 6 GiB available to the experiment. The driver starts two full matched runs on seeds 4 and 17, a separate single-ledger comparison, a pair of scalar and three-way ingress trials, three allocation controls and a count of triples with distinct stripes. It checks the resulting CSVs under `$WORK/results/three`. The default affinity sets are OWNER_CPUS=4-8, MEMORY_CPUS=2,3 and INGRESS_CPUS=0-8. Change these to match your machine and avoid other heavy work during timing.

From the placement directory, run `python3 profile/check_three.py three-results` to validate the committed data. Each pair performs a complete comparison of retry arrays in the JVM after each block. Offline checks validate the counts, samples, memory and queue accounting. Exact retries are not reconstructed from the summary CSVs.
