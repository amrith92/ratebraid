# Shared exact memory: measured utility, density, and trade-offs

**Experimental, shared host.** The studies are synthetic virtual-time
single-owner replays, not dedicated hardware or HTTP throughput. Timing
forks warm with the same complete workload on a separate limiter first.
Trace seeds are matched; internal salts are independently random. Graph
measurements use one separate seed per configuration/load, and count
all reachable gate state, including page directories and arena residue
storage. Actual obligations count independently audited live debt across
keyed namespaces, not stored exact entries or information-theoretic bits.

116 measured JVM forks (92 timing, 24 graph), 32,544,000 offered
attempts; zero observed unsafe grants. Warmup offers excluded.
Separately, Java unit tests exercise all supported page sizes, reserve
separation, fractional expiry, two-entry page release, failed borrow,
300,000 fractional attempts, 4,000 concurrent composed attempts,
maintenance, rejection nondebit and unsupported modes. Inherited
lifecycle contracts pass. Lean audits 13 theorem statements; bounded
TLC explores 208,579 generated, 14,193 distinct states to exhaustion.
Broken-release violates Conservation; broken-ownership violates
Isolation. These are model and implementation checks, not a proof
of JVM bytecode.

## Nominal, rotating skew (24,000 offers per phase)

Phase 0 results: medians over three timing seeds and one independent
graph seed. Both route-cohort and total oracle count fidelity are
100% for shared-4, Bucket4j and custom exact across every phase/seed;
no same-history legal denials were observed for those engines.

| Engine | Grants/oracle | Protected/oracle | Graph MiB | Live keyed obligations/MiB | p99 / p99.9 us |
|---|---:|---:|---:|---:|---:|
| Shared 4-slot pages | 100% | 100% | 4.572 | 5,154 | 3.61 / 100.42 |
| Isolated hybrid | 84.42% | 100% | 3.889 | 5,078 | 5.08 / 91.96 |
| Bucket4j/Caffeine | 100% | 100% | 10.927 | 2,157 | 23.54 / 547.26 |
| Dynamic primitive exact | 100% | 100% | 0.584 | 40,376 | 7.46 / 180.52 |

The pooled mode admits about 2.39x the live debt obligations per MiB
of Bucket4j/Caffeine at matched utility. Its larger footprint than
the fixed independent hybrid buys higher fidelity under skew; under
nominal balanced demand both achieve 100% and the independent
hybrid is denser. Dynamic exact is much smaller at nominal pressure,
and can grow with the workload. Latency is noisy: at skew phase 1,
shared p99 is 2.61us, Bucket4j 2.30us, and p99.9 102.08/150.46us.
No universal latency advantage follows. The synchronous 4-slot
idle maintenance sweep costs about 29ms at phase boundaries outside
the timed calls; an operational scheduler must pace that cost.

## Long-recovery pressure (120,000 offers per phase)

Initial 64-slot arena, equal exact-slot budgets rather than exact
byte parity, first pressure phase (five timing seeds):

| Engine | Skew utility | Balanced utility | Skew low-volume cohort | Graph MiB (skew) |
|---|---:|---:|---:|---:|
| Shared 64 | 60.83% | 38.65% | 93.60% | 4.030 |
| Shared 64 half | 22.43% | 34.16% | 86.90% | 3.247 |
| Isolated hybrid | 28.53% | 79.68% | 100% | 3.889 |
| Bucket4j/Caffeine | 100% | 100% | 100% | 47.620 |
| Dynamic primitive exact | 100% | 100% | 100% | 4.396 |

The shared arena releases all 1,280 borrowed 64-slot pages before the
second/third pressure phases; the independently growing primitive
ledger's reachable graph grows 4.396 -> 8.365 -> 12.334 MiB as the
hot route changes (idle tables are not eagerly swept). The pooled
arena remains bounded at 4.030 MiB. It still does not preserve full
utility; stronger exact storage is a useful algorithmic comparator.

The three-seed page granularity experiment reproduces the initial
64-slot behavior and tests smaller pages:

| Pages | Skew utility | Balanced utility | Skew low-volume | Skew graph MiB | Balanced obligations/MiB |
|---|---:|---:|---:|---:|---:|
| 64 | 60.84% | 38.39% | 93.17% | 4.030 | 11,263 |
| 16 | 61.13% | 41.53% | 97.04% | 4.139 | 11,971 |
| 4 | 61.30% | 56.18% | 100% | 4.572 | 14,582 |

Four-slot pages reduce sparse-page fragmentation and improve the
skew cohort in these traces, but do **not** guarantee goodput
isolation: balanced protected utility is 89.17%. Balanced pressure
utility is still lower than independent hybrid (79.68%) at a
larger graph footprint. Directory overhead and maintenance scans
increase as granularity falls; configuration remains experimental,
default mode unchanged.

Next: reduce fragmentation with demand-proportional logical
placement (e.g. segmented/extendible hashing with incremental moves),
add enforceable surplus entitlements or per-policy borrow ceilings
for stronger service isolation, reduce directory/maintenance cost,
then benchmark at equal graph budget and at >=99% exact fidelity,
including contended multi-owner/open-loop dedicated runs.
No general memory or latency superiority follows from these results.

## Evidence and replay

- [Initial pressure matrix](pressure/report.md), including raw CSVs and randomized order.
- [Page granularity](granularity/report.md), including raw CSVs and order.
- [Nominal matrix](nominal/report.md), including raw CSVs and order.
- [Lean](lean-final.log), [TLC](Pool.log), [broken release](PoolBrokenRelease.log),
  [broken ownership](PoolBrokenOwnership.log), [JUnit](tests.log).
- [Source and dependency provenance](provenance.txt).
- [Initial to final source diff](initial-to-final.patch): the first
  matrix used static 64-slot address math. The granularity study
  includes 64 as a recheck with generalized page size; nominal runs
  add the 24,000-offer workload. Reverse the diff from final source
  to reproduce the initial benchmark.
