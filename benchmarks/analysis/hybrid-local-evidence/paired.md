# Paired hybrid study (descriptive seed uncertainty)

Delta is hybrid minus control. Positive grant delta is higher utility; negative p99.9 delta is faster. Latency omitted when either aggregate or labelled-good grant utility differs by more than 1 percentage point in any seed. Graphs are single instrumentation snapshots at the same phase; dynamic control peaks may be higher. No process RSS equality is claimed. The supplied generator uses virtual arrival time, not open-loop wall time.


## Scale 1, recovery 64s, pressure-1

| Hybrid slots | Control | Paired seeds | Grant Δ pp | Good Δ pp | Late-good Δ pp | p99.9 Δ % | Graph MiB (hybrid / control) |
|---:|---|---:|---:|---:|---:|---:|---:|
| 57344 | exact-fixed (131072, 4096) | 1 | -3.97 [-3.97, -3.97] range | -3.59 [-3.59, -3.59] range | +6.18 [+6.18, +6.18] range | — | 4.04 / 4.00 |
| 57344 | exact-fifo-fixed (131072, 4096) | 1 | -3.97 [-3.97, -3.97] range | -3.59 [-3.59, -3.59] range | +6.18 [+6.18, +6.18] range | — | 4.04 / 6.00 |
| 57344 | ratebraid (16384, 4096) | 1 | +25.03 [+25.03, +25.03] range | +25.36 [+25.36, +25.36] range | +5.30 [+5.30, +5.30] range | — | 4.04 / 3.93 |
| 360448 | exact-fixed (524288, 4096) | 1 | +0.00 [+0.00, +0.00] range | +0.02 [+0.02, +0.02] range | +0.03 [+0.03, +0.03] range | +799.54 [+799.54, +799.54] range | 15.60 / 16.00 |
| 360448 | exact-fifo (0, 4096) | 1 | +0.00 [+0.00, +0.00] range | +0.02 [+0.02, +0.02] range | +0.03 [+0.03, +0.03] range | +1172.50 [+1172.50, +1172.50] range | 15.60 / 20.00 |
| 360448 | exact-shrink (0, 4096) | 1 | +0.00 [+0.00, +0.00] range | +0.02 [+0.02, +0.02] range | +0.03 [+0.03, +0.03] range | +984.06 [+984.06, +984.06] range | 15.60 / 16.00 |
| 360448 | ratebraid (65536, 4096) | 1 | +44.58 [+44.58, +44.58] range | +44.26 [+44.26, +44.26] range | +78.16 [+78.16, +78.16] range | — | 15.60 / 14.43 |
| 360448 | bucket4j (0, 4096) | 1 | +0.00 [+0.00, +0.00] range | +0.02 [+0.02, +0.02] range | +0.03 [+0.03, +0.03] range | +194.29 [+194.29, +194.29] range | 15.60 / 167.54 |

## Scale 1, recovery 64s, pressure-2

| Hybrid slots | Control | Paired seeds | Grant Δ pp | Good Δ pp | Late-good Δ pp | p99.9 Δ % | Graph MiB (hybrid / control) |
|---:|---|---:|---:|---:|---:|---:|---:|
| 57344 | exact-fixed (131072, 4096) | 1 | -3.89 [-3.89, -3.89] range | -3.73 [-3.73, -3.73] range | +6.87 [+6.87, +6.87] range | — | 4.04 / 4.00 |
| 57344 | exact-fifo-fixed (131072, 4096) | 1 | -3.22 [-3.22, -3.22] range | -3.08 [-3.08, -3.08] range | +6.87 [+6.87, +6.87] range | — | 4.04 / 6.00 |
| 57344 | ratebraid (16384, 4096) | 1 | +25.07 [+25.07, +25.07] range | +25.11 [+25.11, +25.11] range | +6.11 [+6.11, +6.11] range | — | 4.04 / 3.93 |
| 360448 | exact-fixed (524288, 4096) | 1 | +0.00 [+0.00, +0.00] range | -0.01 [-0.01, -0.01] range | -0.03 [-0.03, -0.03] range | +124.10 [+124.10, +124.10] range | 15.60 / 16.00 |
| 360448 | exact-fifo (0, 4096) | 1 | +0.00 [+0.00, +0.00] range | -0.01 [-0.01, -0.01] range | -0.03 [-0.03, -0.03] range | +130.75 [+130.75, +130.75] range | 15.60 / 20.00 |
| 360448 | exact-shrink (0, 4096) | 1 | +0.00 [+0.00, +0.00] range | -0.01 [-0.01, -0.01] range | -0.03 [-0.03, -0.03] range | +60.51 [+60.51, +60.51] range | 15.60 / 16.00 |
| 360448 | ratebraid (65536, 4096) | 1 | +42.26 [+42.26, +42.26] range | +42.44 [+42.44, +42.44] range | +76.31 [+76.31, +76.31] range | — | 15.60 / 14.43 |
| 360448 | bucket4j (0, 4096) | 1 | +0.00 [+0.00, +0.00] range | -0.01 [-0.01, -0.01] range | -0.03 [-0.03, -0.03] range | -49.32 [-49.32, -49.32] range | 15.60 / 166.12 |

## Scale 1, recovery 64s, drain-late

| Hybrid slots | Control | Paired seeds | Grant Δ pp | Good Δ pp | Late-good Δ pp | p99.9 Δ % | Graph MiB (hybrid / control) |
|---:|---|---:|---:|---:|---:|---:|---:|
| 57344 | exact-fixed (131072, 4096) | 1 | -5.20 [-5.20, -5.20] range | -6.68 [-6.68, -6.68] range | +0.00 [+0.00, +0.00] range | — | 4.04 / 4.00 |
| 57344 | exact-fifo-fixed (131072, 4096) | 1 | -25.37 [-25.37, -25.37] range | -25.95 [-25.95, -25.95] range | +0.00 [+0.00, +0.00] range | — | 4.04 / 6.00 |
| 57344 | ratebraid (16384, 4096) | 1 | +0.02 [+0.02, +0.02] range | +0.00 [+0.00, +0.00] range | +0.30 [+0.30, +0.30] range | -10.84 [-10.84, -10.84] range | 4.04 / 3.93 |
| 360448 | exact-fixed (524288, 4096) | 1 | -0.18 [-0.18, -0.18] range | -0.30 [-0.30, -0.30] range | +0.00 [+0.00, +0.00] range | +57.70 [+57.70, +57.70] range | 15.60 / 16.00 |
| 360448 | exact-fifo (0, 4096) | 1 | -0.18 [-0.18, -0.18] range | -0.30 [-0.30, -0.30] range | +0.00 [+0.00, +0.00] range | -95.05 [-95.05, -95.05] range | 15.60 / 2.00 |
| 360448 | exact-shrink (0, 4096) | 1 | -0.18 [-0.18, -0.18] range | -0.30 [-0.30, -0.30] range | +0.00 [+0.00, +0.00] range | +42.51 [+42.51, +42.51] range | 15.60 / 16.00 |
| 360448 | ratebraid (65536, 4096) | 1 | +42.11 [+42.11, +42.11] range | +42.49 [+42.49, +42.49] range | +1.21 [+1.21, +1.21] range | — | 15.60 / 14.43 |
| 360448 | bucket4j (0, 4096) | 1 | -0.18 [-0.18, -0.18] range | -0.30 [-0.30, -0.30] range | +0.00 [+0.00, +0.00] range | -98.41 [-98.41, -98.41] range | 15.60 / 12.29 |
