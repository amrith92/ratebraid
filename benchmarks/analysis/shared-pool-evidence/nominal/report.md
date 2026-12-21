# Shared exact page arena: exploratory shared-host comparison

Fresh warmed timing forks and separate reachable-graph runs. Virtual time; not HTTP or dedicated latency.

| Mode | JVM forks | Offers | Unsafe |
|---|---:|---:|---:|
| time | 24 | 1,728,000 | 0 |
| graph | 8 | 576,000 | 0 |

## nominal-skew

| Phase | Engine | Grant/oracle % | Protected/oracle % | Graph MiB | Live keyed obligations/MiB | p99 / p99.9 µs | Released pages | Free pages | Maintenance ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 0 | shared-4 | 100.00 | 100.00 | 4.572 | 5,154 | 3.61 / 100.42 | 0 | 9123 | 26.17 |
| 0 | isolated | 84.42 | 100.00 | 3.889 | 5,078 | 5.08 / 91.96 | 0 | 0 | 0.01 |
| 0 | bucket4j | 100.00 | 100.00 | 10.927 | 2,157 | 23.54 / 547.26 | 0 | -1 | 0.00 |
| 0 | exact | 100.00 | 100.00 | 0.584 | 40,376 | 7.46 / 180.52 | 0 | -1 | 0.00 |
| 1 | shared-4 | 100.00 | 100.00 | 4.572 | 5,156 | 2.61 / 102.08 | 11357 | 9115 | 28.79 |
| 1 | isolated | 84.39 | 100.00 | 3.889 | 5,056 | 2.09 / 53.30 | 0 | 0 | 0.00 |
| 1 | bucket4j | 100.00 | 100.00 | 11.054 | 2,133 | 2.30 / 150.46 | 0 | -1 | 0.00 |
| 1 | exact | 100.00 | 100.00 | 1.076 | 21,914 | 7.06 / 92.03 | 0 | -1 | 0.00 |
| 2 | shared-4 | 100.00 | 100.00 | 4.572 | 5,153 | 2.18 / 86.17 | 11365 | 9125 | 28.56 |
| 2 | isolated | 84.35 | 100.00 | 3.889 | 5,051 | 2.00 / 49.41 | 0 | 0 | 0.00 |
| 2 | bucket4j | 100.00 | 100.00 | 11.172 | 2,109 | 2.04 / 123.86 | 0 | -1 | 0.00 |
| 2 | exact | 100.00 | 100.00 | 1.568 | 15,025 | 7.10 / 101.60 | 0 | -1 | 0.00 |

## nominal-balanced

| Phase | Engine | Grant/oracle % | Protected/oracle % | Graph MiB | Live keyed obligations/MiB | p99 / p99.9 µs | Released pages | Free pages | Maintenance ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 0 | shared-4 | 100.00 | 100.00 | 4.572 | 5,327 | 4.52 / 122.69 | 0 | 8842 | 24.39 |
| 0 | isolated | 100.00 | 100.00 | 3.889 | 6,264 | 5.66 / 104.34 | 0 | 0 | 0.01 |
| 0 | bucket4j | 100.00 | 100.00 | 11.254 | 2,164 | 9.00 / 498.07 | 0 | -1 | 0.00 |
| 0 | exact | 100.00 | 100.00 | 0.677 | 35,956 | 7.73 / 103.09 | 0 | -1 | 0.00 |
| 1 | shared-4 | 100.00 | 100.00 | 4.572 | 5,332 | 2.48 / 92.90 | 11638 | 8837 | 34.20 |
| 1 | isolated | 100.00 | 100.00 | 3.889 | 6,269 | 2.35 / 59.53 | 0 | 0 | 0.00 |
| 1 | bucket4j | 100.00 | 100.00 | 11.260 | 2,165 | 2.49 / 117.95 | 0 | -1 | 0.00 |
| 1 | exact | 100.00 | 100.00 | 0.677 | 35,984 | 7.15 / 81.83 | 0 | -1 | 0.00 |
| 2 | shared-4 | 100.00 | 100.00 | 4.572 | 5,334 | 1.99 / 85.70 | 11643 | 8826 | 34.88 |
| 2 | isolated | 100.00 | 100.00 | 3.889 | 6,272 | 1.59 / 86.37 | 0 | 0 | 0.00 |
| 2 | bucket4j | 100.00 | 100.00 | 11.263 | 2,165 | 2.42 / 135.85 | 0 | -1 | 0.00 |
| 2 | exact | 100.00 | 100.00 | 0.677 | 36,002 | 7.08 / 91.03 | 0 | -1 | 0.00 |

Live keyed obligations/MiB counts outstanding actual-grant debts across independent keyed namespaces in the same graph fork; not exact retained entries or information bits.
Protected is a measurement-only low-volume route cohort, not a guaranteed service class. Unequal grant utility precludes unconditional latency rankings.
Maintenance time is measured separately; it is an explicit, synchronous clock-domain sweep at phase boundaries.
