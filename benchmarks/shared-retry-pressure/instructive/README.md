# Profiling shared exact placement under pressure

Compare [the combined backend before this change](https://github.com/amrith92/ratebraid/commit/13e77293627eec359387f7b5c94fafc53dc25a7d) with the version that reuses prepared lookups. All measurements below use a shared Linux VM with nine visible processors, a Xeon Platinum 8573C and OpenJDK 21.0.13.1. No default selector or budget changed.

## What the sampler found

[Instructive](https://github.com/richardstartin/instructive/tree/95442062c7c30353c77892ab203bae14c9672947) recorded six million churn offers per version, after eight warmup passes. The profiler runs separately from latency measurements. Each of ten placement seeds was used six times. Before this change, the churn profile had 706 timer samples, including 143 in `PermitLedger.prepareFixed`, 78 in `commitLifecycle` and 41 in `SegmentedExactTier.append`. The hottest sampled PC in prepare was a key comparison after a dependent array load. See [instruction samples](samples.csv). A sampled PC can be adjacent to the expensive instruction. JIT inlining and the number of samples differ across forks, so the sample ratios alone cannot establish a speedup.

A separate diagnostic build of Instructive recorded thread CPU timer overruns with a 1 ms interval. In one 50.07 ms churn call on the prior version, two samples in `prepareFixed` reported 25 and 23 missed expirations. Scheduling or delayed delivery can produce a gap of this kind. These two samples do not identify a 50 ms instruction. This diagnostic did not contribute to any latency score.

The exact tier searched a key in preparation, then walked the same chain at commit even when nothing changed. With all pages out on loan, a page-aligned append could sweep, traverse another chain, then take the shared monitor just to discover there was no free page. The change validates the lookup using the existing version word. It checks for exhaustion again after sweeping, before walking the insertion chain. The reserve owner and tag checks remain in place. The full search remains available when a sibling moved an entry or a shared match expired.

[Separate work counters](work.csv) measure one million offers per row on disposable builds. Churn chain steps in lookup fell from 7,472,344 to 3,753,056. Chain steps in append fell from 3,718,558 to 164,162. Calls to the synchronized page allocator fell from 894,236 to 5,120. The returned grant count stayed at 991,516. The counts include every keyed budget. The instrumentation is outside the library.

## Approval and latency checks

[Full pairs](paired.csv) and [medians](summary.csv) use the [matched protocol](../README.md). Here baseline is the prior combined selector and tuned is this revision. Each arm received 53 million offers in five alternating pairs across 15 cases. Every pair had identical decision digests, repeat counts and reachable bytes, with zero unsafe grants. All 40 million Twitter cache-derived decisions per arm agreed with the exact reference. The million-account median recovered 98.507% of initial misses with seven repeat refusals and 10,717,168 reachable bytes. The undersized returning case still recovered only 7.143%. This comparison measures retained limiter state and excludes JVM and profiler memory.

| Workload | Call p99 before → after, µs | Call p99.9 before → after, µs | Lower p99 in pairs |
| --- | ---: | ---: | ---: |
| Churn | 1.342 → 1.357 | 61.535 → 58.939 | 3/5 |
| Returning | 4.399 → 3.179 | 72.881 → 93.649 | 4/5 |
| Returning, larger table | 1.850 → 1.485 | 63.572 → 67.524 | 4/5 |
| Million | 1.331 → 1.281 | 58.729 → 58.062 | 5/5 |
| Flash | 1.441 → 1.534 | 53.931 → 63.288 | 3/5 |
| Hot route | 0.834 → 0.628 | 27.851 → 16.599 | 5/5 |
| Stock | 1.302 → 1.013 | 14.198 → 28.394 | 4/5 |

The [verification log](checks.txt) includes 187 passing core tests and 128 legal concurrent histories, 72 with measured overlap. Lean checks conditional equivalence of the new lookup and publication path. The existing arithmetic, bytecode and bounded state checks passed, including 15 TLC models. Each of 33 deliberately broken controls triggered its expected error.

## Scheduled time and VM interference

The [paced Admission Bench replay](paced.csv) measures from scheduled arrival to completion. Each version ran in five fresh JVMs using independent production salts, with 100,000 offers per case in each JVM. All five million offers passed the safety audit. Independent salts can change collision counts, so use the matched data above to assess approval equivalence. Late starts are over 100 µs behind schedule. An [earlier series](paced-first.csv) overlapped the work-counter run during the first baseline process and is reported separately.

| Workload | Scheduled p99 before → after, ms | Late starts before → after | Lower p99 in pairs |
| --- | ---: | ---: | ---: |
| churn | 8.90 → 6.72 | 36,572 → 16,967 | 2/5 |
| returning | 4.88 → 18.81 | 46,251 → 24,342 | 1/5 |
| flash | 1.89 → 1.39 | 49,996 → 25,565 | 3/5 |
| hot-route | 5.05 → 4.04 | 35,426 → 40,648 | 4/5 |
| stock | 3.31 → 2.86 | 17,663 → 38,497 | 2/5 |

The [host diagnostic](host.csv) uses the churn schedule, 100,000 offers one every 10 µs, on two pinned vCPUs. Each arm and CPU has one JVM with five measured passes after warmup. A separate observer reads the worker CPU's steal counter in /proc/stat roughly every 2 ms. A long event is a call or gap outside a call lasting at least 10 ms. The overlap check uses a window from 3 ms before to 5 ms after each event to allow for coarse reporting. This counts correlations and cannot assign every pause to a cause. Sampling resolution is 10 ms on this host.

Even with admission bypassed, 17 of 19 long events overlapped a positive steal increment. With the new code, five of seven did. The prior version had no such 10 ms events in this small pinned sample. On CPU 2 the scheduled median p99 rose from 2.43 to 3.00 ms. On CPU 8 it fell from 1.79 to 1.71 ms. The change reduces repeated work. It does not eliminate scheduling stalls. No sample was removed. Recheck with reserved CPU capacity before setting a service latency objective.

The [pinned returning control](returning-host.csv) used the two waves of the returning schedule. All ten decision digests matched their respective baselines. Scheduled p99 medians fell from 3.62 to 2.40 ms on CPU 2 and from 2.34 to 1.79 ms on CPU 8. Call p99 fell from 2.990 to 2.114 µs and 2.638 to 1.696 µs respectively. The clock-only scheduled medians were 2.62 and 1.31 ms. CPU 8 recorded median steal of 330 ms before and 160 ms after per 1.5 s replay. These results do not isolate the cause of the returning regression seen in fresh JVMs. The two experiments differ in affinity, warmup, placement salts and host load.

A [waiting experiment](waiting.csv) compared the original spin loop with parking for the remaining delay whenever it exceeded 2 µs. Six alternating pairs per CPU preserved all decision digests. With admission enabled, median scheduled p99 went from 2.30 to 9.65 ms on CPU 2 and from 3.60 to 19.50 ms on CPU 8. The benchmark keeps its original schedule and waiting policy.

## Reproduction

Use a clean checkout, the tools in the parent README and the trusted agent from the pinned Instructive revision above. The profiler records compiled-method data locally. Keep raw recordings private unless reviewed. No agent is loaded by the library.

```sh
d=benchmarks/shared-retry-pressure
PRESSURE_BASELINE=13e77293627eec359387f7b5c94fafc53dc25a7d bash "$d/prepare.sh"
bash "$d/matrix.sh" "$d/out/paired"
python3 "$d/audit.py" "$d/out/paired"
bash "$d/instructive/profile.sh" "$AGENT_JAR" "$d/out/paired" "$d/out/profile"
python3 "$d/instructive/samples.py" "$d/out/profile"
bash "$d/paced.sh" "$d/out/fresh"
python3 "$d/score_paced.py" "$d/out/fresh"
python3 "$d/audit.py" "$d/instructive/paired.csv" | diff - "$d/instructive/summary.csv"
```

The agent was built locally with the pinned upstream Java and C++ sources and matching JDK headers. `Hot.java` uses the public Sampler and Recorder APIs. Its per-PC output includes the compile ID and byte offset into the same run's code. For x86-64 use `objdump -D -b binary -m i386:x86-64 -Mintel` on the corresponding binary. The offsets in samples.csv are decimal. See the [verification argument](../../../formal/compacting/README.md#reusing-segmented-probes) for the lock and version assumptions.

To repeat the auxiliary Linux experiment on a machine with CPUs 0–8 available,
run `bash "$d/instructive/host.sh" "$d/out/paired" "$d/out/host"`. For returning use
`bash "$d/instructive/host.sh" "$d/out/paired" "$d/out/returning" returning`. Inspect
the raw times, events and CPU counters alongside the summary. This is a
separate busy-waiting diagnostic without Instructive.
The version in the script omits the inactive profiler hooks from this run.
