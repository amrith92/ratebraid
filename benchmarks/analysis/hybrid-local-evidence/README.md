# Local feasibility, not dedicated benchmark

Pinned baseline `b03d3d19e7b363410217a5ea976990dc3beb3377` plus the
hybrid sources in this branch. Shared host. The two preliminary timing
CSVs are exploratory configuration selection, before final formatting;
the warm-smoke and footprint-wide CSVs use the final implementation
with the updated scale-aware harness. Seed 82, 64-second recovery,
scale 1. Full first-pressure aggregate count (200,999) for wide hybrid;
reachable graph 16,362,456 bytes (15.604 MiB) across phases. Narrow
hybrid admitted 74,601 of 200,999, but did not have the hard zero
late-cohort insertion cliff of the narrow fixed exact. Do not claim a
latency win or publish percentages as dedicated results.

TLC and Lean logs are independent local verification. Reproduce with
the scripts in formal/hybrid; the intentional mutation fails.

The complete shared-host smoke matrix ran ten timing forks, ten graph
forks and six four-worker-wave forks (one seed per configuration).
See report.md and the three raw CSVs; no unsafe grants across 21,840,000
attempts, not statistically independent safety trials. Wide hybrid
matched aggregate grants at 15.604 MiB against 16.001 MiB fixed exact;
the latter had better late-cohort utility and timing in this seed.
The narrow hybrid recovered some late arrivals denied by fixed exact,
but had lower aggregate utility. Therefore neither configuration
establishes competitive superiority on its own.

The dedicated run 50796513109 passed the build/contract gate but the
provider's fr-par-2 offer was sold out, with zero resources and no
rental attempted. No dedicated results are included here. The Lean
audit now lists all 17 theorems (including the rebase_bound helper).

An additional shared-host 4x, seed-82 smoke confirms pressure beyond
the configured exact tier: 301,572/803,999 admissible first-pressure
grants for wide hybrid, 330,466/803,999 for fixed exact, 803,999/803,999
for dynamic exact FIFO. Late labelled-good cohorts grant 1,551/40,326
for hybrid versus zero for fixed exact (dynamic FIFO grants all).
All three observe zero unsafe grants. This is not an equal-memory
comparison with dynamic exact, nor a fairness guarantee. The unmerged
dedicated study is pinned to 0e4fdca (same engine and replay source).

For a paired analysis of the dedicated artifact's CSVs, run
`python3 benchmarks/analysis/hybrid-paired.py <results-directory>`.
This includes descriptive paired-seed percentile intervals (five
matched traces), reports only ranges when there are fewer seeds, and
suppresses timing ranks at unmatched aggregate/labelled-good utility.
