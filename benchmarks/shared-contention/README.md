# Shared exact placement under contention

Compare [the baseline](https://github.com/amrith92/ratebraid/commit/b9c39b1157d4d415c779ecfaa0fefe7edddb4899)
with this checkout. Both versions run the same Admission Bench code. Both
use the original direct and shared configurations, including the same
8,192-slot exact pool and 16,384 tag slots. No production salts are fixed.

## Recorded comparison

[Raw CSVs](results) compare the baseline above with
[77fc834](https://github.com/amrith92/ratebraid/commit/77fc834536c3ffe80fc180ab9fac1b00bcfb2687).
The shared adapter used `withCompactingTagIndex(16384, false)`. The
one-argument selector `withCompactingTagIndex(16384)` delegates to that
same configuration. The [results and limitations](../../docs/BENCHMARKS.md#shared-exact-placement)
include the adverse synthetic results.

Each version has separate direct and shared matrix files, five paced
rounds, two contention and focus JVMs, bounded histories and a paired
replay. [JFR counts](results/samples.csv) refer to separate recordings.
Compaction appeared in 825 of 3,705 shared worker samples before the
change and 210 of 2,141 after it. Total sampled ledger park time fell
from 34.97 to 26.89 worker-seconds. The archive omits recordings and raw
cache inputs.

To audit the recorded rows without rerunning the study, start in the
pinned Admission Bench checkout and set `study` to the absolute path of
this directory.

```bash
PYTHONPATH=. python3 "$study/check.py" "$study/results"
```

## Run

Use Linux with JDK 21, Python 3.10+, Git and the tools required by
[Admission Bench](https://github.com/amrith92/admission-bench/tree/5296537f6a41d61f8fe01a21942e348671736c72).
Start in a clean Ratebraid checkout with the baseline available locally.

```bash
study="$PWD/benchmarks/shared-contention"
work=$(mktemp -d)
git clone https://github.com/amrith92/admission-bench.git "$work/ab"
cd "$work/ab"
git checkout 5296537f6a41d61f8fe01a21942e348671736c72
bash "$study/run.sh" "$work/results"
PYTHONPATH=. python3 "$study/check.py" "$work/results"
```

## Interpretation

* The contention suite uses two fresh JVMs per revision in baseline,
  candidate, candidate, baseline order. Each runs the original two warmup
  and five timed rounds with shuffled adapters. Report the median of the
  ten per-run statistics, including refusals. Each burst issues 100,000
  calls at virtual time zero. The hot account must grant once.
* Focus repeats the same eight-worker hot-tenant sample in isolation.
  Six warmup bursts precede twelve measured ones in each JVM. Report
  this series separately, even when the mixed suite disagrees.
* Five paced runs alternate revision and adapter order. This includes
  scheduling delay from each synthetic offer's due time. The logical
  Twitter and synthetic matrix is a separate accuracy experiment. Timing
  the matrix would mix parsing, heap traversal and independent audits.
* The JFR run samples worker stacks every millisecond and records parks
  and monitor waits of at least ten microseconds. Counts include inlined
  callees. Park duration is summed over workers, so it can exceed elapsed
  time. Do not use profiled latencies for the comparisons.
* The ordinary matrix checks five fresh placements per case. A separate
  single-threaded differential test rewrites salt generation only in
  temporary source copies. Two rounds of all thirteen cases use identical
  salt sequences and must produce byte-identical rows, including every
  decision digest. This isolates placement randomness from changes to
  storage behavior. The harness fails if either shared revision misses
  any Twitter decision or returns an unsafe grant.
* Twitter clients stand in for tenants, whole keys for accounts. Offers
  are spaced evenly in source order inside each second. Budgets are
  imposed by the harness. These are cache traces with synthetic policies.

The [proof notes](../../formal/compacting/README.md) cover the lower
bound, the signed header, the origin-change guard and the failure modes
that would otherwise let a stale bound affect a live debt.
