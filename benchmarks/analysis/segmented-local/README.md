# Segmented storage replay

Candidate [4a432a2](https://github.com/amrith92/ratebraid/commit/4a432a2fa149f39643a6e6ea0a906889ea9b08fe). 150 timing JVMs and 50 graph JVMs processed 48,960,000 measured offers. No unsafe grants were observed. All control oracles agreed on each trace.

Exploratory shared-host replay. The five shapes ran concurrently on separate logical CPUs 1 to 5 in the order skew, balanced, overlap, nominal-balanced, nominal-skew. Do not infer dedicated latency from these timings.

Java 21 with Serial GC, 512 MiB initial and 2 GiB maximum heap. One fresh JVM per engine, shape and seed. Timed forks warm up with a separate full replay. Seeds 82 through 84 generate matched traces. Salts are randomized independently. Graph forks use seed 82 and no warmup. See [configuration and definitions](../../SHARED-POOL.md).

Grant and protected percentages are ratios of counts summed over phases within a fork, then medians across seeds. Ranges show the minimum and maximum fork ratios. The comparison oracle follows its own admission history. Legal denials against actual history are separate in the CSV. Live / mapped counts shared records at each owner’s last observed clock. Idle stripes can lag the end of the phase. The fill ratio excludes free pages, reserves and overflow. Graph and outstanding keyed debts per MiB are phase medians from the graph fork. Debt includes obligations represented by overflow.

Timing columns show medians of per-phase percentiles within forks, then across forks. They measure the local admission call across grants and denials, with separate phase-boundary maintenance. They exclude HTTP, clock pacing and end-to-end queueing. Different grant rates change the work performed. Each overlap phase also appears separately because its debt carries forward.

## What changed

Balanced pressure exposed the original regression. Under the same
16-slot page size and shared capacity, packing raised occupancy from
15.87% to nearly 100% and grants from 41.63% to 94.60% of the oracle.
The packed layout also changes private placement and spill selection,
so this comparison measures the complete storage policy. At nearly
the same graph size as isolated storage, compact reached 78.27%
versus 79.62% balanced and 63.31% versus 28.51% skewed. Neither
configuration consistently matched the dynamic primitive exact ledger.
The latter resizes under demand and did particularly well on balanced
traffic.

Overlapping peaks still starve late borrowers. [Additional diagnostics](cadence/)
explain why frequent maintenance reclaimed pages without restoring
admission. Do not use the pool as a substitute for a dedicated service
entitlement. [Formal evidence](formal/) includes Lean and TLC logs,
including the two expected counterexamples.

## balanced

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 38.67 | 38.66–38.68 | 86.94 | 11.58 | 4.030 | 11,387 | 2.98 | 137.16 | 6.67 |
| shared-16 | 41.63 | 41.58–41.76 | 86.71 | 15.87 | 4.139 | 11,956 | 2.61 | 112.57 | 6.40 |
| shared-4 | 56.04 | 55.97–56.12 | 89.26 | 36.94 | 4.572 | 14,580 | 3.25 | 187.69 | 33.84 |
| isolated | 79.62 | 79.59–79.68 | 100.00 | – | 3.889 | 24,407 | 2.70 | 182.82 | 0.01 |
| packed | 94.60 | 94.59–94.65 | 99.86 | 100.00 | 4.451 | 25,312 | 3.59 | 233.24 | 17.24 |
| wide | 94.64 | 94.58–94.67 | 99.90 | 100.00 | 4.701 | 23,982 | 3.23 | 195.12 | 23.52 |
| matched | 80.82 | 80.81–80.86 | 98.40 | 100.00 | 4.017 | 23,924 | 3.29 | 206.91 | 7.10 |
| compact | 78.27 | 78.23–78.33 | 99.97 | 99.48 | 3.888 | 23,938 | 3.56 | 176.96 | 9.57 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 48.760 | 2,451 | 6.16 | 236.31 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 2.771 | 43,119 | 7.73 | 112.31 | 0.00 |

## skew

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 60.90 | 60.78–60.96 | 93.59 | 62.36 | 4.030 | 17,424 | 2.01 | 71.17 | 6.33 |
| shared-16 | 61.12 | 60.93–61.13 | 97.07 | 63.22 | 4.139 | 16,981 | 2.05 | 81.31 | 9.53 |
| shared-4 | 61.34 | 61.21–61.55 | 100.00 | 68.72 | 4.572 | 15,355 | 2.32 | 78.99 | 28.96 |
| isolated | 28.51 | 28.38–28.54 | 100.00 | – | 3.889 | 8,424 | 1.89 | 38.76 | 0.01 |
| packed | 71.62 | 71.61–71.65 | 100.00 | 98.22 | 4.451 | 18,516 | 2.05 | 80.50 | 11.93 |
| wide | 83.04 | 82.99–83.06 | 99.87 | 99.73 | 4.701 | 20,321 | 2.50 | 89.94 | 19.59 |
| matched | 66.26 | 66.19–66.28 | 98.32 | 99.88 | 4.017 | 18,980 | 2.30 | 80.18 | 9.64 |
| compact | 63.31 | 63.30–63.39 | 99.98 | 99.04 | 3.888 | 18,754 | 2.10 | 88.16 | 9.80 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 48.643 | 2,376 | 3.09 | 141.24 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 8.365 | 13,817 | 5.62 | 61.79 | 0.00 |

## overlap

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 26.16 | 26.05–26.19 | 49.91 | 44.58 | 4.030 | 17,413 | 2.91 | 124.05 | 2.21 |
| shared-16 | 26.27 | 26.08–26.27 | 51.89 | 45.06 | 4.139 | 17,071 | 2.61 | 106.26 | 9.36 |
| shared-4 | 27.33 | 27.24–27.36 | 67.84 | 49.46 | 4.572 | 15,397 | 2.89 | 132.54 | 38.45 |
| isolated | 26.88 | 26.83–27.14 | 97.57 | – | 3.889 | 16,079 | 2.49 | 111.60 | 0.01 |
| packed | 33.57 | 33.56–33.62 | 67.46 | 72.29 | 4.451 | 18,497 | 3.44 | 161.36 | 9.84 |
| wide | 33.67 | 33.64–33.73 | 55.13 | 74.00 | 4.701 | 20,308 | 3.06 | 126.87 | 16.60 |
| matched | 27.64 | 27.63–27.64 | 48.74 | 67.28 | 4.017 | 18,996 | 3.07 | 120.60 | 9.10 |
| compact | 27.33 | 27.33–27.35 | 61.69 | 68.03 | 3.888 | 18,738 | 3.09 | 142.81 | 5.27 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 92.472 | 2,425 | 6.44 | 220.21 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 8.709 | 26,188 | 7.30 | 106.17 | 0.00 |

## nominal-balanced

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 98.50 | 98.50–98.58 | 100.00 | 4.96 | 4.030 | 5,949 | 2.86 | 169.52 | 6.11 |
| shared-16 | 99.78 | 99.75–99.81 | 100.00 | 9.10 | 4.139 | 5,874 | 2.65 | 185.74 | 13.69 |
| shared-4 | 100.00 | 100.00–100.00 | 100.00 | 26.78 | 4.572 | 5,332 | 4.18 | 289.74 | 39.14 |
| isolated | 100.00 | 100.00–100.00 | 100.00 | – | 3.889 | 6,269 | 3.30 | 218.92 | 0.00 |
| packed | 100.00 | 100.00–100.00 | 100.00 | 81.09 | 4.451 | 5,477 | 2.96 | 257.20 | 10.99 |
| wide | 100.00 | 100.00–100.00 | 100.00 | 81.26 | 4.701 | 5,185 | 5.12 | 202.53 | 17.06 |
| matched | 100.00 | 100.00–100.00 | 100.00 | 81.38 | 4.017 | 6,069 | 2.96 | 202.81 | 13.87 |
| compact | 100.00 | 100.00–100.00 | 100.00 | 55.22 | 3.888 | 6,270 | 4.77 | 219.89 | 7.39 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 11.260 | 2,165 | 6.71 | 381.39 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 0.677 | 35,984 | 8.88 | 205.69 | 0.00 |

## nominal-skew

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 100.00 | 100.00–100.00 | 100.00 | 25.60 | 4.030 | 5,848 | 3.14 | 249.61 | 7.83 |
| shared-16 | 100.00 | 100.00–100.00 | 100.00 | 28.16 | 4.139 | 5,694 | 3.82 | 205.73 | 16.69 |
| shared-4 | 100.00 | 100.00–100.00 | 100.00 | 41.64 | 4.572 | 5,154 | 3.06 | 266.44 | 41.57 |
| isolated | 84.41 | 84.13–84.58 | 100.00 | – | 3.889 | 5,054 | 3.59 | 174.11 | 0.00 |
| packed | 100.00 | 100.00–100.00 | 100.00 | 95.85 | 4.451 | 5,295 | 3.10 | 194.04 | 13.02 |
| wide | 100.00 | 100.00–100.00 | 100.00 | 95.65 | 4.701 | 5,013 | 4.57 | 212.06 | 19.76 |
| matched | 100.00 | 100.00–100.00 | 100.00 | 95.60 | 4.017 | 5,867 | 2.96 | 216.28 | 15.71 |
| compact | 100.00 | 100.00–100.00 | 100.00 | 85.30 | 3.888 | 6,062 | 2.68 | 161.15 | 7.09 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 11.054 | 2,133 | 22.33 | 612.18 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 1.076 | 21,914 | 8.91 | 132.55 | 0.00 |

## overlap phase 1

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 61.08 | 60.80–61.09 | 93.31 | 62.49 | 4.030 | 17,413 | 5.24 | 192.89 | 3.46 |
| shared-16 | 61.12 | 60.77–61.25 | 96.93 | 63.13 | 4.139 | 17,071 | 3.69 | 166.19 | 3.24 |
| shared-4 | 61.35 | 61.02–61.35 | 100.00 | 68.49 | 4.572 | 15,397 | 4.80 | 223.65 | 26.71 |
| isolated | 28.61 | 28.37–28.66 | 100.00 | – | 3.889 | 8,481 | 3.96 | 114.58 | 0.01 |
| packed | 71.65 | 71.63–71.67 | 100.00 | 98.12 | 4.451 | 18,497 | 5.24 | 190.76 | 3.96 |
| wide | 83.05 | 82.99–83.13 | 99.83 | 99.76 | 4.701 | 20,308 | 4.82 | 287.10 | 20.82 |
| matched | 66.18 | 66.16–66.24 | 98.20 | 99.88 | 4.017 | 18,996 | 4.47 | 175.70 | 10.18 |
| compact | 63.40 | 63.40–63.47 | 100.00 | 99.31 | 3.888 | 18,738 | 3.92 | 178.39 | 7.49 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 47.620 | 2,425 | 6.44 | 254.92 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 4.396 | 26,273 | 7.57 | 117.79 | 0.00 |

## overlap phase 2

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 9.38 | 9.36–9.42 | 34.81 | 63.19 | 4.030 | 19,990 | 2.80 | 118.11 | 2.21 |
| shared-16 | 9.82 | 9.76–9.89 | 42.46 | 64.01 | 4.139 | 19,731 | 2.40 | 96.14 | 10.76 |
| shared-4 | 12.30 | 12.27–12.37 | 76.93 | 68.51 | 4.572 | 18,415 | 2.84 | 132.54 | 38.45 |
| isolated | 26.71 | 26.39–26.96 | 99.89 | – | 3.889 | 16,210 | 2.38 | 105.81 | 0.00 |
| packed | 20.87 | 20.83–21.02 | 79.00 | 99.53 | 4.451 | 23,760 | 3.13 | 155.88 | 22.23 |
| wide | 10.31 | 10.26–10.34 | 53.16 | 99.93 | 4.701 | 22,762 | 3.06 | 121.27 | 20.97 |
| matched | 9.51 | 9.46–9.54 | 37.95 | 99.95 | 4.017 | 21,630 | 3.07 | 119.78 | 8.02 |
| compact | 11.00 | 10.99–11.00 | 67.57 | 99.80 | 3.888 | 21,936 | 3.09 | 142.81 | 1.97 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 92.472 | 2,466 | 6.20 | 417.46 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 8.709 | 26,188 | 7.31 | 105.05 | 0.00 |

## overlap phase 3

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 6.85 | 6.74–6.91 | 15.86 | 8.25 | 4.030 | 6,318 | 2.91 | 122.81 | 1.64 |
| shared-16 | 6.59 | 6.49–6.60 | 10.52 | 8.04 | 4.139 | 6,262 | 2.61 | 106.26 | 9.36 |
| shared-4 | 7.20 | 7.13–7.26 | 22.25 | 12.04 | 4.572 | 6,449 | 2.89 | 107.44 | 41.16 |
| isolated | 25.51 | 25.42–25.73 | 92.40 | – | 3.889 | 16,079 | 2.49 | 118.57 | 0.02 |
| packed | 6.75 | 6.73–6.83 | 18.21 | 22.71 | 4.451 | 8,321 | 3.44 | 159.29 | 9.84 |
| wide | 5.98 | 5.97–6.05 | 7.24 | 22.34 | 4.701 | 7,880 | 2.93 | 111.94 | 13.78 |
| matched | 5.90 | 5.84–5.95 | 4.28 | 2.09 | 4.017 | 5,146 | 2.91 | 120.60 | 8.72 |
| compact | 6.32 | 6.32–6.37 | 12.29 | 4.82 | 3.888 | 5,897 | 3.08 | 104.29 | 2.63 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 133.505 | 1,959 | 10.02 | 208.90 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 12.771 | 20,477 | 7.12 | 106.17 | 0.00 |

