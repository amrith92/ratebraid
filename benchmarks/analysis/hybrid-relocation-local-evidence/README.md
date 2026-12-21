# Shared-host relocation comparison (not dedicated)

45 warmed fresh JVM timing forks, 75,600,000 attempts, 0 observed unsafe grants. Matched trace seeds 82–86. Same wide configuration of 8,192 sketch columns and 360,448 exact slots, fixed exact comparison 524,288 slots. v1 and v2 retain independently salted placements, so seed matching controls offered traffic, not exact internal hash layout. Timing rank is exploratory on the shared host.

| Scale / recovery | Variant | Grant / oracle % | Good / oracle % | Late good / oracle % | p99 / p99.9 µs |
|---|---|---:|---:|---:|---:|
| 1x / 4s | fixed | 100.000 | 100.000 | 100.000 | 0.719 / 41.420 |
| 1x / 4s | v1 | 100.000 | 100.000 | 100.000 | 1.620 / 96.214 |
| 1x / 4s | v2 | 100.000 | 100.000 | 100.000 | 1.329 / 85.612 |
| 1x / 64s | fixed | 100.000 | 100.000 | 100.000 | 0.825 / 30.607 |
| 1x / 64s | v1 | 100.000 | 100.000 | 100.000 | 1.460 / 40.729 |
| 1x / 64s | v2 | 100.000 | 100.000 | 100.000 | 1.711 / 40.615 |
| 4x / 64s | fixed | 41.099 | 40.913 | 0.000 | 0.779 / 29.711 |
| 4x / 64s | v1 | 37.444 | 37.185 | 3.802 | 1.621 / 34.490 |
| 4x / 64s | v2 | 40.383 | 40.039 | 3.578 | 1.911 / 37.046 |

At scale 4 pressure-1, paired v2 minus v1:
- aggregate grant pp: median +2.944; range +2.893 to +3.002.
- labelled-good pp: median +2.897; range +2.773 to +2.958.
- late-labelled-good pp: median -0.235; range -0.283 to -0.150.

v2 closes much of the wide fixed-exact admission gap at pressure, with a small trade-off in late-cohort utility. At scale 1 utility matches; latency is still worse than fixed exact. At 4x unequal utility prevents meaningful performance ranks. Dedicated paired validation is required.
