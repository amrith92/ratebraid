# Shared exact placement with retry recovery under pressure

See the [Instructive follow-up](instructive/README.md) for the current code. The tables below describe the earlier experiment at [13e7729](https://github.com/amrith92/ratebraid/commit/13e77293627eec359387f7b5c94fafc53dc25a7d).

The two arms use the same experimental [combined backend](../../docs/COMPACTING_TAG_INDEX.md#experimental-shared-placement-with-retry-recovery).
The [baseline](https://github.com/amrith92/ratebraid/commit/794bebfb9f0e222e23135e95002c2812e2b57793)
is the first commit in this change. The second commit adds the expiry shortcut
and reduces directory reads. Existing builder defaults stay in effect.

## Matched Admission Bench replay

Five alternating pairs per case on a shared Linux VM. Values are medians of
five per-process percentiles in microseconds. Time covers the call to the
three-budget adapter using the logical workload clock. Each arm processed
53 million offers. The score compared decisions against the exact reference
and checked safety independently against the history of actual grants.

| Workload | p99 before → after | p99.9 before → after | Lower p99 in pairs | Missed approvals in either arm |
| --- | ---: | ---: | ---: | ---: |
| Churn, 16,384 slots | 3.495 → 1.540 | 83.887 → 43.763 | 5/5 | 850 |
| Returning, 16,384 | 5.081 → 3.415 | 102.999 → 70.423 | 4/5 | 23,746 |
| Returning, 65,536 | 1.207 → 1.545 | 48.722 → 50.378 | 1/5 | 9 |
| Million, 1,156,720 | 1.552 → 1.441 | 61.550 → 75.339 | 3/5 | 467 |
| Flash | 1.564 → 1.103 | 27.449 → 27.986 | 5/5 | 0 |
| Hot route | 0.726 → 0.816 | 10.848 → 18.505 | 2/5 | 0 |
| Scarce stock | 1.020 → 1.000 | 14.448 → 22.927 | 3/5 | 0 |

All 75 pairs had equal SHA-256 decision digests, approval and retry counts,
and reachable bytes. Both implementations had zero unsafe grants. All
40 million Twitter decisions per arm matched the exact oracle, including
373,624 approvals per standard cluster006 replay. Six of eight Twitter
profiles had a higher median p99 after tuning. See the [full table](results/summary.csv)
and [raw pairs](results/logical.csv). The pressure improvement does not
generalize to every tail or load.

Recovery is the fraction of first-wave misses admitted on their eligible
return, calculated per run before taking the median. For a million accounts
it was 98.507% with seven repeat refusals and 10,717,168 bytes in both arms.
At 16,384 slots the 50,000-account returning workload recovered only 7.143%
of first-wave misses. Most misses there were new refusals on the second
wave. At 65,536 slots recovery was 100%. The reserve helps with collisions
and cannot compensate for arbitrary capacity shortfalls.

## Plain shared placement as a memory control

The [supplemental replay](results/shared-control.csv) uses the same five
seeds and the tuned build for both selectors. Each row below compares
plain shared placement to the combined selector at equal tag counts.
All 15 combined decision digests also matched the main experiment.
Fixed order makes these rows unsuitable for a latency comparison.

| Slots | Reachable bytes, shared → combined | Median repeat refusals | Median missed approvals |
| --- | ---: | ---: | ---: |
| 16,384 | 1,104,488 → 1,090,672 | 20 → 20 | 23,746 → 23,746 |
| 65,536 | 1,497,704 → 1,483,888 | 4 → 0 | 12 → 9 |
| 1,156,720 | 10,743,272 → 10,717,168 | 450 → 7 | 912 → 467 |

## Where the time went

On alternating churn and returning inputs (4 million offers per recording),
`IndexedOverflow.compact` was on 1,874 of 4,496 sampled replay stacks
[before](results/baseline-profile.csv) and 151 of 2,505 [after](results/tuned-profile.csv).
These are inclusive JFR sample shares. The tuned version skips a scan only
when the existing header proves every lane live. Otherwise it decodes each
source block once per 16 lanes. An initial [coarse bound](results/coarse.csv)
improved churn but failed to improve returning p99 (3.923 → 4.008 µs).
The final layout spends spare early clock bits on a finer bound. Later
epochs use a coarser bound and keep the same clock range. A single sticky
interest flag can cost extra reserve probes. The figures do not isolate
the contribution of each individual change.

## Scheduled arrivals

In a separate [paced replay](results/paced.csv) of the five stock synthetic
cases, the harness measures from scheduled arrival until completion.
The [medians](results/paced-summary.csv) include host stalls and backlog.
Late means starting over 100 µs behind schedule. Each arm uses fresh
random placement salts, five JVMs and 100,000 offers per case per JVM.
All 5 million offers passed the safety audit. Unlike the logical replay,
these independent salts can change collision counts.

| Workload | Scheduled p99 before → after, ms | Late starts before → after |
| --- | ---: | ---: |
| Churn | 7.47 → 15.96 | 42,141 → 33,376 |
| Returning | 11.14 → 2.71 | 54,690 → 14,888 |
| Flash | 2.55 → 1.12 | 49,203 → 23,134 |
| Hot route | 2.36 → 2.14 | 33,629 → 27,260 |
| Scarce stock | 3.07 → 3.26 | 35,551 → 11,226 |

Churn p99 was worse in three of five pairs. Its tuned p99 ranged
from 2.64 to 66.12 ms. Returning improved in three of five pairs.
An earlier [paced series](results/overlap.csv) overlapped with TLC
during its first rounds and is excluded from this table. The whole
series was repeated after model checking finished. Treat these tails
as exploratory. Verify scheduled latency under your own traffic before
enabling the combined backend.

## Inputs and limits

* [Admission Bench](https://github.com/amrith92/admission-bench/tree/5296537f6a41d61f8fe01a21942e348671736c72)
  supplies the trace parser, synthetic generators, independent scorers,
  scheduled replay and conformance checks. The added adapter selects
  `withSharedRetryAwareTagIndex` on both sides. The pinned service and
  keyed tenant and account share one staged batch.
* [Twitter cache traces](https://github.com/twitter/cache-trace/tree/1c503676d6972d4394a360e09162149a6c00f516)
  supply client ID as tenant and key as account. Stable sort by second,
  preserve file order on ties and place request i of n at floor(i × 10⁹ / n)
  ns within the second, starting at i = 0. Chosen service rate/burst pairs
  are 8,000/800 for 001 and 006, 4,000/400 for 002, and 1,000/100 for 003.
  Tenants use 16/4. Tight profiles use 500/50 service and 1/1 tenant.
  Accounts always use 1/1. Rates are per second. These are cache accesses
  with imposed timing and budgets. They cannot establish production
  admission behavior or which clients are legitimate.
* Standard synthetic cases have 100,000 offers each. Returning-sized
  changes only the number of tag slots. Million repeats one million
  accounts in 128 tenants after one second, spaced 500 ns apart in each
  wave, with 1,000,000/1,000,000 service and 10,000/10,000 tenant.
  The reserve has 8 positions per stripe at 16,384 or 65,536 slots and
  64 at 1,156,720. The shared exact pool has 8,192 slots.
* OpenJDK 21.0.13.1, Xeon Platinum 8573C, nine visible processors,
  6 GiB logical and 2 GiB paced/profile maximum heaps. Each logical pair
  uses two JVMs with alternating order, four warmups each on churn and
  returning, then a disposable warmup of up to 50,000 offers and an
  explicit GC request before each fresh gate. The disposable logical
  builds reset placement seeds 5001–5005 per case. Ordinary builds retain
  random salts. The heap agent measures the object graph reachable from
  the candidate after replay, excluding the trace and scoring structures.
  It does not measure peak RSS, temporary allocations or native memory.
  The sample size and scheduling noise limit performance conclusions.

## Verification and reproduction

[Local check output](results/verification.txt) covers 183 passing core tests,
Lean conservation and atomicity lemmas, Z3 storage transitions and header
bytecode checks, 2,816 staged bytecode scenarios, and 15 bounded TLC
models with 33 expected failures of broken variants. The [proof scope](../../formal/compacting/README.md)
includes explicit assumptions about lock ownership and the common clock.
The whole JVM execution remains outside that proof. Admission Bench passed
six sequential vectors, including partial-debit probes, and found a legal
ordering for each of [128 concurrent histories](results/histories.csv).
66 had recorded overlap. Those small histories complement the forced
collision and translation tests in core.

Use a full Git checkout including the baseline commit, JDK 21, Linux,
Python 3.10+, Bash, curl and GNU tools. Run from the repository root
with fresh output directories and no competing jobs. Preparation downloads
and verifies pinned dependencies and traces. The overlay lives under
the ignored out directory. For the recorded run the same baseline sources
and verified downloads were available locally.

```sh
d=benchmarks/shared-retry-pressure
bash "$d/prepare.sh"
bash "$d/matrix.sh" "$d/out/logical"
python3 "$d/audit.py" "$d/out/logical"
bash "$d/footprint.sh" "$d/out/logical" > "$d/out/shared-control.csv"
bash "$d/diagnostics.sh" "$d/out/diagnostics"
bash "$d/paced.sh" "$d/out/pace"
python3 "$d/score_paced.py" "$d/out/pace"
```

Audit the archived data without downloading any inputs.

```sh
d=benchmarks/shared-retry-pressure
python3 "$d/audit.py" "$d/results/logical.csv" | diff - "$d/results/summary.csv"
python3 "$d/score_paced.py" "$d/results/paced.csv" | diff - "$d/results/paced-summary.csv"
```
