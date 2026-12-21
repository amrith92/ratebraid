# Segmented pair admission under skew

Keep the current defaults. Try adaptive pages when **hash stripes within a policy** have sustained uneven demand. Measure that skew first. A popular individual key still needs only one exact record. Balancing a large random population across stripes was faster with the baseline.

```java
var limiter = RatebraidLimiter.builder()
        .withShardCapacity(22528)
        .withSketch(4, 512)
        .withAdaptiveSegmentedExactMemory(48704, 6144, 16)
        .build();
```

The preallocated arena holds 48,704 shared records. Each keyed policy retains 6,144 private slots plus a separate overflow sketch. Its stripes collectively borrow at most 1,408 pages of 16 slots. A stripe can address twice its nominal allowance, capped at 65,535 slots and at the policy limit. A partial last page consumes a full page. The policy cap must be page-aligned. Continue running bounded maintenance. Unused slots in a partially live page stay with the owner. A policy cap is a ceiling and provides no guarantee of shared pages.

## Why these changes

A linked lookup first reads the page mapping and then the next link. The processor needs the previous result to form the next address. Holding a stripe or a shared route lock while repeating that walk adds waiting time for peers. Instructive on JDK 21 identified two dependent loads per iteration in three C2 loops on the baseline. The prepare, commit and append loops had 77, 58 and 32 samples respectively. These are loop samples, with possible nesting. There were 626 CPU samples in that recording.

* Preserve the matched slot or the complemented miss depth in the existing probe. Earlier mutations invalidate the position via the stripe version. Recheck on a version change. An expired match can be overwritten only after consulting the overflow estimate. Deletion cannot lengthen the chain. Recount a full chain when compaction removes records.
* Skip a sweep only when the current whole clock is strictly below a lower bound on stored deadlines. Equality still checks fractional residue. The hint can become stale low and lose the optimization.
* Move capacity at page boundaries. The arena monitor rechecks both budgets together, and publishes a refund only after clearing the page. A volatile hint can avoid a futile monitor acquisition. No per-request shared budget counter is required. Larger preallocated directories shorten expected chains at a measurable memory cost.

The CPU window used 64 warmup rounds and 400 recorded rounds of 32,000 fresh pairs including maintenance. Fixed and adaptive recordings had 460 and 386 CPU samples respectively. The largest adaptive compiled method was now checkPair (150 samples). Inlining and compilation boundaries vary. An earlier reuse-only probe had 649 samples. These recordings guide investigation and provide neither a latency measurement nor hardware cache-miss counts.

## Results on a shared VM

Baseline is 6525ebc. Timings exclude the profiler and footprint agent. Four callers used one route and 32,000 fresh accounts, each immediately retried once. Each JVM warmed 12 rounds then measured 64,000 closed-loop offers with a fresh limiter and frozen time after initialization. The table gives medians over eight paired forks per mode. The latency columns measure **granted requests only**, in microseconds.

| Mode | Grants before → adaptive | Grant p99 | Lower p99 pairs | Grant p99.9 | Lower p99.9 pairs |
| --- | ---: | ---: | ---: | ---: | ---: |
| Shared route | 29,648.5 → 29,690.5 | 17.51 → 8.62 | 7/8 | 197.35 → 140.63 | 5/8 |
| Incremental pair escrow | 29,646.5 → 29,699.5 | 1.83 → 1.57 | 8/8 | 115.43 → 106.90 | 5/8 |

All-call p99 went from 12.14 to 7.01 µs for shared and 1.69 to 1.49 µs for escrow. Denial p99 went from 10.25 to 4.89 µs and 1.57 to 1.41 µs respectively. See [individual forks](contended.csv). A discarded pilot froze the escrow clock at initialization. The harness now advances it before admission and asserts a minimum grant count.

The single-caller trace used two independent sets of eight matched seeds. Cells give the two sets of medians separately. These closed-loop service times exclude upstream queueing.

| Phase | Grants before | Grants adaptive | Before grant p99 (ns) | Adaptive grant p99 (ns) |
| --- | ---: | ---: | ---: | ---: |
| Balanced | 30,400 / 30,400 | 30,400 / 30,400 | 554.5 / 554.5 | 600 / 591 |
| Peak | 34,238.5 / 34,308.5 | 34,235 / 34,313 | 671 / 626 | 509 / 475.5 |
| Rotation | 34,228 / 34,274 | 34,231 / 34,256.5 | 831 / 740.5 | 609.5 / 507.5 |
| Partial recovery | 30,185 / 30,171.5 | 30,387.5 / 30,383.5 | 688 / 691 | 473.5 / 497 |
| After rotation debt expires | 30,131 / 30,116.5 | 30,378.5 / 30,381 | 647.5 / 638 | 708 / 428.5 |
| Half the stripes | 16,368.5 / 16,362 | 27,636 / 27,618 | 608 / 611.5 | 549.5 / 428.5 |

Eligible first attempts were 30,400 per normal phase and 91,200 per peak or rotation. The main adaptive configuration lost zero protected first attempts across these traces. Peak still rejected most eligible requests. Balanced grant p99 regressed in both blocks. Deep tails were unstable. In the second half-stripe test grant p99.9 **rose from 3.01 to 25.54 µs**. No lower p99.9 guarantee follows. The next experiment should separate lock wait from lock hold under fixed offered load on isolated cores and measure scheduling gaps, queue delay, grants and retries together.

## Memory and attribution

| Arm | Graph bytes | Pool slots | Policy cap | Sketch width | Heads per stripe |
| --- | ---: | ---: | ---: | ---: | ---: |
| before | 2,051,888 | 48,704 | 22,528 | 512 | 32 |
| fixed | 2,053,936 | 48,704 | 22,528 | 512 | 32 |
| elastic | 2,125,680 | 48,704 | 22,528 | 512 | 128 |
| elastic-fit | 2,052,424 | 46,608 | 21,504 | 448 | 128 |
| elastic-small | 2,051,608 | 47,952 | 22,528 | 448 | 64 |
| elastic-narrow | 2,035,568 | 48,704 | 22,528 | 384 | 64 |

The graph walk sums distinct reachable instance sizes with the exclusions in [Footprint](../convergence/Footprint.java). It excludes external batches and JVM overhead. The main comparison adds 73,792 bytes (3.6%). The fixed arm isolates the lookup and sweep changes together. It still admitted only 16,374 in the first half-stripe test. Adaptive also changes the directory, so the trial cannot assign the entire effect to lending alone.

The two 64-head experiments use a source overlay only. The near-equal-byte small arm lost 189 protected grants at rotation and 1,404 during partial recovery. The narrow arm kept all protected grants but lost about 273 median peak grants against its baseline. The fit arm lost four protected grants and about 1,146 median peak grants. Keep the full arena when protection matters and budget explicitly for metadata.

## Reproduce

Build the baseline fat jar in a separate checkout of 6525ebc with `./gradlew :benchmarks:jmhJar`. From this checkout run the following with a new output directory. Set INSTRUCTIVE_DIST to a locally built Instructive distribution to include the optional CPU windows. The agent used here had SHA-256 `14a98d5c83e2d8846ed6af55fc080eea7df8fcc5bf002da29b4a191cc03da907`.

```sh
CPUS=1-5 bash benchmarks/segmented-pairs/run.sh /absolute/path/to/baseline-jmh.jar /tmp/pair-run
```

The harness compiles the changed classes as Java 17 overlays. Measurements used OpenJDK 21.0.13.1, Xeon Platinum 8573C, 512 MiB heap and Serial GC. GC logs showed no collection pauses in the 96 timing JVMs. OS preemption, compilation and safepoints remain possible. Hardware counters were unavailable.

[Block 1200](1200-summary.csv) and [block 1210](1210-summary.csv) each use eight four-arm rotations of order 0,1,3,2. Workload seeds match within a block. Internal salts vary independently. Each JVM runs eight warmups and one 416,000-offer trace. The first phase is uniform, then approximately 95% of fresh traffic rotates among three policies and the remainder targets a separate protected policy. The last two phases deliberately select opposite halves of the public stripe hash. Uncontrolled production traffic may exhibit much less skew. Every twentieth request retries the previous key. The reference admits all first attempts. A retry after a conservative denial can still be legal, so legalDenied counts missed opportunities under the actual grant history. A separate 15,360-position maintenance pass precedes each phase and is timed independently.

Quantiles use nearest rank. Durations are nanoseconds, g and d denote grants and denials, over10 and over100 count calls at least 10 and 100 µs. Deltas are matched against the baseline. The allocated column in raw traces measures calling-thread bytes for the entire admission loop. The separate graph pass measures reachable bytes.

The Lean lemmas cover page accounting, the deadline lower bound and the miss depth bound. AdaptivePages checks exclusive ownership, clearing and policy caps over 19,168 reachable states with two policies, two stripes each and three pages. Mutations skip a debit, publish dirty memory or trust a stale hint. These checks model the protocol. Java tests cover implementation details including version invalidation, fractional expiry, concurrency and route conservation.
