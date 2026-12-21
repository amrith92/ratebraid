# Shared exact page arena: exploratory shared-host comparison

Fresh warmed timing forks and separate reachable-graph runs. Virtual time; not HTTP or dedicated latency.

| Mode | JVM forks | Offers | Unsafe |
|---|---:|---:|---:|
| time | 50 | 18,000,000 | 0 |
| graph | 10 | 3,600,000 | 0 |

## skew

| Phase | Engine | Grant/oracle % | Protected/oracle % | Graph MiB | Live keyed obligations/MiB | p99 / p99.9 µs | Released pages | Free pages | Maintenance ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 0 | shared | 60.83 | 93.60 | 4.030 | 17,463 | 2.49 / 85.62 | 0 | 0 | 4.79 |
| 0 | shared-half | 22.43 | 86.90 | 3.247 | 7,984 | 2.45 / 79.73 | 0 | 0 | 1.66 |
| 0 | isolated | 28.53 | 100.00 | 3.889 | 8,461 | 2.77 / 92.60 | 0 | 0 | 0.01 |
| 0 | bucket4j | 100.00 | 100.00 | 47.620 | 2,425 | 2.65 / 121.99 | 0 | -1 | 0.00 |
| 0 | exact | 100.00 | 100.00 | 4.396 | 26,273 | 5.76 / 76.43 | 0 | -1 | 0.00 |
| 1 | shared | 60.91 | 93.67 | 4.030 | 17,405 | 1.85 / 80.79 | 1280 | 0 | 6.55 |
| 1 | shared-half | 22.33 | 87.69 | 3.247 | 8,006 | 1.91 / 65.36 | 640 | 0 | 2.38 |
| 1 | isolated | 28.38 | 100.00 | 3.889 | 8,445 | 1.67 / 59.84 | 0 | 0 | 0.00 |
| 1 | bucket4j | 100.00 | 100.00 | 48.643 | 2,376 | 2.44 / 125.60 | 0 | -1 | 0.00 |
| 1 | exact | 100.00 | 100.00 | 8.365 | 13,817 | 5.70 / 68.01 | 0 | -1 | 0.00 |
| 2 | shared | 61.00 | 93.54 | 4.030 | 17,445 | 1.82 / 70.32 | 1280 | 0 | 5.75 |
| 2 | shared-half | 22.67 | 87.09 | 3.247 | 7,969 | 1.61 / 41.66 | 640 | 0 | 7.43 |
| 2 | isolated | 28.57 | 100.00 | 3.889 | 8,446 | 1.69 / 69.01 | 0 | 0 | 0.02 |
| 2 | bucket4j | 100.00 | 100.00 | 49.628 | 2,329 | 2.34 / 98.15 | 0 | -1 | 0.00 |
| 2 | exact | 100.00 | 100.00 | 12.334 | 9,369 | 5.61 / 59.40 | 0 | -1 | 0.00 |

## balanced

| Phase | Engine | Grant/oracle % | Protected/oracle % | Graph MiB | Live keyed obligations/MiB | p99 / p99.9 µs | Released pages | Free pages | Maintenance ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 0 | shared | 38.65 | 86.87 | 4.030 | 11,354 | 2.28 / 78.11 | 0 | 0 | 5.75 |
| 0 | shared-half | 34.16 | 86.90 | 3.247 | 12,441 | 2.63 / 81.08 | 0 | 0 | 4.14 |
| 0 | isolated | 79.68 | 100.00 | 3.889 | 24,357 | 4.10 / 104.62 | 0 | 0 | 0.01 |
| 0 | bucket4j | 100.00 | 100.00 | 48.760 | 2,451 | 2.78 / 180.52 | 0 | -1 | 0.00 |
| 0 | exact | 100.00 | 100.00 | 2.771 | 43,119 | 5.73 / 75.60 | 0 | -1 | 0.00 |
| 1 | shared | 38.75 | 86.92 | 4.030 | 11,473 | 1.55 / 65.58 | 1280 | 0 | 2.26 |
| 1 | shared-half | 34.03 | 86.84 | 3.247 | 12,427 | 1.55 / 63.49 | 640 | 0 | 6.99 |
| 1 | isolated | 79.63 | 100.00 | 3.889 | 24,395 | 1.74 / 90.39 | 0 | 0 | 0.00 |
| 1 | bucket4j | 100.00 | 100.00 | 48.774 | 2,451 | 2.59 / 114.04 | 0 | -1 | 0.00 |
| 1 | exact | 100.00 | 100.00 | 2.771 | 43,132 | 5.81 / 92.38 | 0 | -1 | 0.00 |
| 2 | shared | 38.74 | 87.34 | 4.030 | 11,400 | 1.69 / 79.12 | 1280 | 0 | 2.46 |
| 2 | shared-half | 34.02 | 87.11 | 3.247 | 12,523 | 1.50 / 70.58 | 640 | 0 | 1.57 |
| 2 | isolated | 79.64 | 100.00 | 3.889 | 24,457 | 1.66 / 72.27 | 0 | 0 | 0.02 |
| 2 | bucket4j | 100.00 | 100.00 | 48.749 | 2,451 | 2.37 / 98.87 | 0 | -1 | 0.00 |
| 2 | exact | 100.00 | 100.00 | 2.771 | 43,109 | 5.70 / 73.41 | 0 | -1 | 0.00 |

Live keyed obligations/MiB counts outstanding actual-grant debts across independent keyed namespaces in the same graph fork; not exact retained entries or information bits.
Protected is a measurement-only low-volume route cohort, not a guaranteed service class. Unequal grant utility precludes unconditional latency rankings.
Maintenance time is measured separately; it is an explicit, synchronous clock-domain sweep at phase boundaries.
