# Lifecycle hybrid dedicated-run report

Virtual-time replay and coordinated waves; not open-loop HTTP latency.
RSS includes oracle, JVM and harness. Graph snapshots isolate the reachable gate graph.
Timings include all attempts; each row is a median across fresh warmed forks.

| Mode | Forks | Offers | Unsafe |
|---|---:|---:|---:|
| Timing | 118 | 144,480,000 | 0 |
| Footprint | 26 | 36,960,000 | 0 |
| Concurrent | 30 | 25,200,000 | 0 |

## Scale 1, recovery 4s
| Engine (width, exact/hot) | Pressure 1 grants / ideal | Late cohort / ideal | Drain late / ideal | Pressure 1 p99 / p99.9 us | Drain late p99.9 us | Pressure graph MiB |
|---|---:|---:|---:|---:|---:|---:|
| bucket4j (0, 4096) | 100.00% | 100.00% | 100.00% | 3.00 / 8.32 | 8.84 | 31.632 |
| exact-fifo (0, 4096) | 100.00% | 100.00% | 100.00% | 0.74 / 4.58 | 0.67 | 3.001 |
| exact-fifo-fixed (131072, 4096) | 100.00% | 100.00% | 100.00% | 0.75 / 1.20 | 1.23 | 6.001 |
| exact-fixed (131072, 4096) | 100.00% | 100.00% | 100.00% | 0.82 / 8.38 | 4.55 | 4.001 |
| exact-fixed (524288, 4096) | 100.00% | 100.00% | 100.00% | 0.82 / 1.49 | 5.42 | 16.001 |
| exact-shrink (0, 4096) | 100.00% | 100.00% | 100.00% | 0.70 / 10.71 | 6.33 | 4.001 |
| hybrid (8192, 57344) | 100.00% | 99.99% | 100.00% | 2.80 / 10.00 | 11.99 | 4.042 |
| hybrid (8192, 360448) | 100.00% | 100.00% | 100.00% | 3.04 / 11.89 | 11.10 | 15.604 |
| ratebraid (16384, 4096) | 57.74% | 55.80% | 100.00% | 2.65 / 7.20 | 11.89 | 3.926 |
| ratebraid (65536, 4096) | 100.00% | 100.19% | 100.00% | 2.40 / 10.27 | 10.84 | 14.426 |

## Scale 1, recovery 64s
| Engine (width, exact/hot) | Pressure 1 grants / ideal | Late cohort / ideal | Drain late / ideal | Pressure 1 p99 / p99.9 us | Drain late p99.9 us | Pressure graph MiB |
|---|---:|---:|---:|---:|---:|---:|
| bucket4j (0, 4096) | 100.00% | 100.00% | 100.00% | 2.43 / 11.01 | 151.31 | 167.535 |
| exact-fifo (0, 4096) | 100.00% | 100.00% | 100.00% | 0.55 / 0.79 | 25.30 | 20.001 |
| exact-fifo-fixed (131072, 4096) | 41.10% | 0.00% | 89.85% | 0.57 / 1.01 | 21.06 | 6.001 |
| exact-fixed (131072, 4096) | 41.10% | 0.00% | 69.56% | 0.81 / 5.03 | 7.49 | 4.001 |
| exact-fixed (524288, 4096) | 100.00% | 100.00% | 100.00% | 0.79 / 1.69 | 5.73 | 16.001 |
| exact-shrink (0, 4096) | 100.00% | 100.00% | 100.00% | 0.67 / 1.02 | 6.23 | 16.001 |
| hybrid (8192, 57344) | 37.15% | 5.77% | 64.30% | 1.86 / 10.89 | 12.04 | 4.042 |
| hybrid (8192, 360448) | 100.00% | 100.00% | 99.79% | 3.10 / 11.33 | 10.95 | 15.604 |
| ratebraid (16384, 4096) | 12.11% | 0.84% | 64.14% | 1.57 / 11.07 | 12.48 | 3.926 |
| ratebraid (65536, 4096) | 55.45% | 22.35% | 57.81% | 3.10 / 10.73 | 14.71 | 14.426 |

## Scale 4, recovery 64s
| Engine (width, exact/hot) | Pressure 1 grants / ideal | Late cohort / ideal | Drain late / ideal | Pressure 1 p99 / p99.9 us | Drain late p99.9 us | Pressure graph MiB |
|---|---:|---:|---:|---:|---:|---:|
| exact-fifo (0, 4096) | 100.00% | 100.00% | 100.00% | 0.71 / 1.01 | 22.23 | 80.001 |
| exact-fixed (131072, 4096) | 6.86% | 0.00% | 77.34% | 0.87 / 1.61 | 9.60 | 4.001 |
| exact-fixed (524288, 4096) | 41.10% | 0.00% | 69.46% | 1.20 / 5.00 | 2.64 | 16.001 |
| hybrid (8192, 57344) | 6.86% | 0.79% | 69.24% | 1.67 / 9.08 | 7.55 | 4.042 |
| hybrid (8192, 360448) | 37.43% | 3.82% | 66.08% | 3.18 / 9.87 | 12.27 | 15.604 |
| ratebraid (65536, 4096) | 12.12% | 0.80% | 64.39% | 1.87 / 7.25 | 6.42 | 14.426 |

## Four-worker waves

| Engine (width, exact/hot) | Pressure 1 grants | Pressure 1 p99 / p99.9 us | Wave attempts/s | Drain late grants | Drain late p99.9 us |
|---|---:|---:|---:|---:|---:|
| exact-fifo (0, 4096) | 200,000 | 24.19 / 229.57 | 796,030 | 6,655 | 559.43 |
| exact-fixed (131072, 4096) | 82,608 | 16.42 / 649.74 | 822,941 | 4,632 | 29.66 |
| exact-fixed (524288, 4096) | 200,000 | 16.17 / 703.93 | 787,697 | 6,655 | 8.02 |
| hybrid (8192, 57344) | 74,723 | 64.10 / 122.15 | 722,583 | 4,258 | 32.90 |
| hybrid (8192, 360448) | 200,000 | 106.19 / 165.09 | 540,129 | 6,643 | 43.27 |
| ratebraid (65536, 4096) | 111,387 | 92.53 / 154.80 | 585,000 | 3,883 | 38.61 |

Raw CSVs include every fork and phase. Dedicated machine identity, CPU affinity, GC and process RSS are in the archive.
