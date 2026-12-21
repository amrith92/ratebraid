# Lifecycle hybrid smoke (NOT dedicated)

Virtual-time replay and coordinated waves; not open-loop HTTP latency.
RSS includes oracle, JVM and harness. Graph snapshots isolate the reachable gate graph.
Timings include all attempts; each row is a median across fresh warmed forks.

| Mode | Forks | Offers | Unsafe |
|---|---:|---:|---:|
| Timing | 10 | 8,400,000 | 0 |
| Footprint | 10 | 8,400,000 | 0 |
| Concurrent | 6 | 5,040,000 | 0 |

## Scale 1, recovery 64s
| Engine (width, exact/hot) | Pressure 1 grants / ideal | Late cohort / ideal | Drain late / ideal | Pressure 1 p99 / p99.9 us | Drain late p99.9 us | Pressure graph MiB |
|---|---:|---:|---:|---:|---:|---:|
| bucket4j (0, 4096) | 100.00% | 100.00% | 100.00% | 2.10 / 91.91 | 2594.58 | 167.535 |
| exact-fifo (0, 4096) | 100.00% | 100.00% | 100.00% | 0.52 / 21.26 | 834.64 | 20.001 |
| exact-fifo-fixed (131072, 4096) | 41.10% | 0.00% | 89.85% | 0.50 / 16.21 | 796.80 | 6.001 |
| exact-fixed (131072, 4096) | 41.10% | 0.00% | 69.68% | 0.67 / 27.28 | 206.98 | 4.001 |
| exact-fixed (524288, 4096) | 100.00% | 100.00% | 100.00% | 0.86 / 30.07 | 26.19 | 16.001 |
| exact-shrink (0, 4096) | 100.00% | 100.00% | 100.00% | 0.68 / 24.95 | 28.98 | 16.001 |
| hybrid (8192, 57344) | 37.12% | 6.18% | 64.48% | 1.48 / 62.69 | 140.64 | 4.042 |
| hybrid (8192, 360448) | 100.00% | 100.03% | 99.82% | 2.80 / 270.48 | 41.30 | 15.604 |
| ratebraid (16384, 4096) | 12.09% | 0.87% | 64.46% | 1.21 / 80.17 | 157.73 | 3.926 |
| ratebraid (65536, 4096) | 55.42% | 21.87% | 57.71% | 2.01 / 49.12 | 141.76 | 14.426 |

## Four-worker waves

| Engine (width, exact/hot) | Pressure 1 grants | Pressure 1 p99 / p99.9 us | Wave attempts/s | Drain late grants | Drain late p99.9 us |
|---|---:|---:|---:|---:|---:|
| exact-fifo (0, 4096) | 200,000 | 4.63 / 158.15 | 422,316 | 6,658 | 2068.47 |
| exact-fixed (131072, 4096) | 82,608 | 4.47 / 336.01 | 341,144 | 4,646 | 26.06 |
| exact-fixed (524288, 4096) | 200,000 | 8.62 / 231.67 | 764,499 | 6,658 | 138.24 |
| hybrid (8192, 57344) | 74,514 | 7.12 / 787.31 | 511,781 | 4,280 | 581.58 |
| hybrid (8192, 360448) | 200,000 | 25.41 / 1095.99 | 485,092 | 6,653 | 155.84 |
| ratebraid (65536, 4096) | 111,410 | 19.69 / 1211.81 | 378,882 | 3,870 | 80.50 |

Raw CSVs include every fork and phase. This smoke run used a shared host. The timing ranks are not performance claims.
