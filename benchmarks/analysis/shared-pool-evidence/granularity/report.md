# Shared exact page arena: exploratory shared-host comparison

Fresh warmed timing forks and separate reachable-graph runs. Virtual time; not HTTP or dedicated latency.

| Mode | JVM forks | Offers | Unsafe |
|---|---:|---:|---:|
| time | 18 | 6,480,000 | 0 |
| graph | 6 | 2,160,000 | 0 |

## skew

| Phase | Engine | Grant/oracle % | Protected/oracle % | Graph MiB | Live keyed obligations/MiB | p99 / p99.9 µs | Released pages | Free pages | Maintenance ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 0 | shared-4 | 61.30 | 100.00 | 4.572 | 15,381 | 2.14 / 66.80 | 0 | 666 | 20.66 |
| 0 | shared-16 | 61.13 | 97.04 | 4.139 | 16,927 | 2.46 / 83.75 | 0 | 0 | 11.06 |
| 0 | shared | 60.84 | 93.17 | 4.030 | 17,416 | 3.00 / 89.59 | 0 | 0 | 5.63 |
| 1 | shared-4 | 61.38 | 100.00 | 4.572 | 15,474 | 1.87 / 67.73 | 19814 | 718 | 36.22 |
| 1 | shared-16 | 61.31 | 97.29 | 4.139 | 16,983 | 1.94 / 73.45 | 5120 | 0 | 9.56 |
| 1 | shared | 60.93 | 93.74 | 4.030 | 17,432 | 1.80 / 63.36 | 1280 | 0 | 4.68 |
| 2 | shared-4 | 61.32 | 100.00 | 4.572 | 15,447 | 1.69 / 42.36 | 19762 | 709 | 21.73 |
| 2 | shared-16 | 60.98 | 97.28 | 4.139 | 17,037 | 1.90 / 67.33 | 5120 | 0 | 10.06 |
| 2 | shared | 61.11 | 93.63 | 4.030 | 17,523 | 2.04 / 72.16 | 1280 | 0 | 2.49 |

## balanced

| Phase | Engine | Grant/oracle % | Protected/oracle % | Graph MiB | Live keyed obligations/MiB | p99 / p99.9 µs | Released pages | Free pages | Maintenance ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 0 | shared-4 | 56.18 | 89.17 | 4.572 | 14,582 | 2.05 / 78.34 | 0 | 0 | 13.39 |
| 0 | shared-16 | 41.53 | 86.72 | 4.139 | 11,971 | 2.60 / 90.00 | 0 | 0 | 9.93 |
| 0 | shared | 38.39 | 86.62 | 4.030 | 11,263 | 2.94 / 83.66 | 0 | 0 | 6.93 |
| 1 | shared-4 | 56.08 | 88.83 | 4.572 | 14,555 | 1.65 / 68.95 | 20480 | 0 | 21.19 |
| 1 | shared-16 | 41.72 | 87.37 | 4.139 | 11,940 | 1.78 / 83.27 | 5120 | 0 | 17.67 |
| 1 | shared | 38.55 | 87.00 | 4.030 | 11,371 | 1.46 / 38.42 | 1280 | 0 | 8.23 |
| 2 | shared-4 | 56.06 | 89.95 | 4.572 | 14,570 | 1.68 / 42.93 | 20480 | 0 | 32.84 |
| 2 | shared-16 | 41.62 | 87.15 | 4.139 | 11,991 | 1.62 / 68.67 | 5120 | 0 | 6.41 |
| 2 | shared | 38.73 | 87.42 | 4.030 | 11,454 | 1.53 / 42.27 | 1280 | 0 | 4.99 |

Live keyed obligations/MiB counts outstanding actual-grant debts across independent keyed namespaces in the same graph fork; not exact retained entries or information bits.
Protected is a measurement-only low-volume route cohort, not a guaranteed service class. Unequal grant utility precludes unconditional latency rankings.
Maintenance time is measured separately; it is an explicit, synchronous clock-domain sweep at phase boundaries.
