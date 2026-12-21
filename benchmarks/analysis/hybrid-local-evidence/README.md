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
