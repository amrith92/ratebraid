# Segmented storage replay

Candidate [4a432a2](https://github.com/amrith92/ratebraid/commit/4a432a2fa149f39643a6e6ea0a906889ea9b08fe). 250 timing JVMs and 50 graph JVMs processed 73,440,000 measured offers. No unsafe grants were observed. All control oracles agreed on each trace.

Dedicated single-core replay on one bare-metal host.

Java 21 with Serial GC, 512 MiB initial and 2 GiB maximum heap. One fresh JVM per engine, shape and seed. Timed forks warm up with a separate full replay. Seeds 82 through 86 generate matched traces. Salts are randomized independently. Graph forks use seed 82 and no warmup. See [configuration and definitions](../../SHARED-POOL.md).

Grant and protected percentages are ratios of counts summed over phases within a fork, then medians across seeds. Ranges show the minimum and maximum fork ratios. The comparison oracle follows its own admission history. Legal denials against actual history are separate in the CSV. Live / mapped counts shared records at each owner’s last observed clock. Idle stripes can lag the end of the phase. The fill ratio excludes free pages, reserves and overflow. Graph and outstanding keyed debts per MiB are phase medians from the graph fork. Debt includes obligations represented by overflow.

Timing columns show medians of per-phase percentiles within forks, then across forks. They measure the local admission call across grants and denials, with separate phase-boundary maintenance. They exclude HTTP, clock pacing and end-to-end queueing. Different grant rates change the work performed. Each overlap phase also appears separately because its debt carries forward.

## Findings

Packing removes most of the wasted mapped space under steady pressure.
With 16-slot pages and 81,920 arena slots in both arms, the sparse layout
held 195,457 live records across 1,228,800 mapped positions summed over
the 15 balanced phase snapshots. Packed held 1,228,772. That is 99.998%
pooled occupancy. The table rounds the median across forks to 100%.
The packed layout also probes two private sets and spills the incoming
debit on exhaustion. This measures the complete policy change.

- **Balanced pressure.** Packed grants increased from 41.63% of the
  oracle for the 16-slot sparse arm to 94.64%. The original 64-slot
  sparse configuration reached 38.58%. Its graph was smaller. With a
  slightly smaller byte budget than that original configuration, the
  matched variant reached 80.86%.
- **Isolated byte budget.** Compact used 4,076,584 reachable bytes and
  isolated used 4,077,520. Compact served 63.36% versus 28.52% skewed
  and 78.29% versus 79.63% balanced. Their outstanding keyed debts per
  MiB were 18,757 versus 8,465 skewed and 23,939 versus 24,374 balanced.
  The strongest benefit at equal bytes came from accommodating skew.
- **Placement ceiling.** Doubling the per-policy ceiling increased skewed
  admission from 71.63% to 83.04% while increasing reachable state by
  0.250 MiB. The same change did little for balanced pressure.
- **Exact controls.** Bucket4j with Caffeine and the dynamic primitive
  ledger both matched the oracle. Bucket4j used 48.760 MiB balanced.
  The resizing primitive implementation used only 2.771 MiB balanced
  and 8.365 MiB skewed. Its balanced p99 was 14.06 µs. Graph snapshots
  omit transient resize peaks. Neither dynamic control has a fixed
  arena ceiling in this trial.
- **Latency and maintenance.** Packed balanced p99 was 4.72 µs versus
  4.28 µs sparse-16 and 5.36 µs isolated. The corresponding synchronous
  phase sweeps took 35.58, 28.34 and 0.03 ms. Maintenance budgets depend
  on the page size and policy ceiling. Compact nominal-balanced p99.9
  reached 3.02 ms. Several forks showed spikes around 3 ms and these
  data cannot identify the cause. There is no general latency win.
- **Overlapping debt.** Packed served 71.63%, 20.98% and 6.79% across
  successive rotations. In the final phase isolated storage served
  25.58% overall and 93.04% of the protected cohort. Packed served
  19.26% of that cohort. Storage ownership and debit conservation alone
  cannot guarantee service levels. [Separate shared-host diagnostics](../segmented-local/cadence/)
  found that even after returning pages, conservative route overflow
  could continue denying otherwise legal requests.

Keep segmentation opt-in. Prefer it where active cardinalities vary
across policies and old peaks have time to recover. With sustained
overlap, measure each cohort through the full transition before choosing
reserve sizes or changing the storage policy.

## Reproduction and audit

Run `python3 summarize.py` in this directory to verify the rows and regenerate the tables.

The machine was a Paris EM-B112X-SSD with two Xeon E5-2620 v3 sockets.
All 300 JVMs ran serially on logical CPU 4. See [host details and build
hashes](host.txt), [randomized order](order.json), [timing rows](time.csv)
and [graph rows](graph.csv). The original archive SHA-256 was
`f37245c7aca817c46077eaadf865870f41c2c27bd6809ebda1b0911cd53b962d`.
Every CSV row matched the corresponding fork log. Host details omit the
machine identifier. CSV line endings and JSON indentation are normalized.
The server and temporary SSH key were removed and the cleanup check
found no remaining resources for the run.

Build the JMH jar and footprint agent using the [benchmark instructions](../../SHARED-POOL.md).
Run from the repository root on a matching dedicated host.

```sh
python3 benchmarks/shared-pool-matrix.py candidate.jar footprint-agent.jar results --cpu 4 \
  --engines shared,shared-16,shared-4,isolated,packed,wide,matched,compact,bucket4j,exact \
  --seeds 82,83,84,85,86 --shapes skew,balanced,nominal-skew,nominal-balanced,overlap
```

The [formal checks](../../../formal/pool/README.md) cover the abstract
storage transitions. Tests exercise indexing and concurrent Java paths.
These runs use synthetic traffic and a single admission thread. Neither
the model nor this benchmark measures contention between multiple
admission threads or production traffic.

## balanced

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 38.58 | 38.49–38.81 | 87.00 | 11.47 | 4.030 | 11,429 | 4.06 | 64.27 | 12.62 |
| shared-16 | 41.63 | 41.61–41.80 | 86.94 | 15.87 | 4.139 | 11,976 | 4.28 | 39.61 | 28.34 |
| shared-4 | 56.05 | 55.98–56.06 | 89.22 | 36.96 | 4.572 | 14,573 | 4.36 | 78.48 | 58.36 |
| isolated | 79.63 | 79.60–79.74 | 100.00 | – | 3.889 | 24,374 | 5.36 | 67.05 | 0.03 |
| packed | 94.64 | 94.61–94.67 | 99.87 | 100.00 | 4.451 | 25,337 | 4.72 | 70.87 | 35.58 |
| wide | 94.62 | 94.60–94.65 | 99.86 | 100.00 | 4.701 | 23,983 | 4.79 | 66.96 | 53.46 |
| matched | 80.86 | 80.83–80.88 | 98.48 | 100.00 | 4.017 | 23,937 | 5.85 | 78.77 | 32.12 |
| compact | 78.29 | 78.16–78.34 | 99.99 | 99.48 | 3.888 | 23,939 | 4.75 | 70.34 | 16.97 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 48.760 | 2,451 | 4.76 | 64.11 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 2.771 | 43,119 | 14.06 | 64.77 | 0.00 |

## skew

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 60.87 | 60.81–61.07 | 93.28 | 62.35 | 4.030 | 17,489 | 4.78 | 61.73 | 12.11 |
| shared-16 | 61.18 | 61.16–61.26 | 97.35 | 63.38 | 4.139 | 17,011 | 4.87 | 20.80 | 28.03 |
| shared-4 | 61.23 | 61.10–61.31 | 100.00 | 68.60 | 4.572 | 15,409 | 4.91 | 62.63 | 83.95 |
| isolated | 28.52 | 28.44–28.60 | 100.00 | – | 3.889 | 8,465 | 4.21 | 63.89 | 0.02 |
| packed | 71.63 | 71.51–71.65 | 100.00 | 98.11 | 4.451 | 18,517 | 4.76 | 67.97 | 41.27 |
| wide | 83.04 | 83.01–83.07 | 99.84 | 99.72 | 4.701 | 20,305 | 4.76 | 71.21 | 59.96 |
| matched | 66.24 | 66.19–66.30 | 98.28 | 99.91 | 4.017 | 18,974 | 4.62 | 69.95 | 42.44 |
| compact | 63.36 | 63.21–63.45 | 99.98 | 99.22 | 3.888 | 18,757 | 4.56 | 63.83 | 25.43 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 48.643 | 2,376 | 4.31 | 67.34 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 8.365 | 13,817 | 14.25 | 61.59 | 0.00 |

## overlap

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 26.12 | 26.08–26.15 | 49.92 | 44.59 | 4.030 | 17,433 | 4.30 | 60.36 | 8.63 |
| shared-16 | 26.26 | 26.23–26.43 | 51.98 | 45.39 | 4.139 | 16,918 | 4.31 | 55.14 | 22.53 |
| shared-4 | 27.40 | 27.30–27.41 | 68.05 | 49.77 | 4.572 | 15,413 | 4.52 | 64.20 | 76.45 |
| isolated | 26.96 | 26.88–27.02 | 97.76 | – | 3.889 | 16,134 | 3.97 | 66.20 | 0.03 |
| packed | 33.61 | 33.57–33.63 | 67.92 | 72.37 | 4.451 | 18,509 | 4.59 | 63.76 | 29.24 |
| wide | 33.70 | 33.68–33.71 | 55.09 | 74.04 | 4.701 | 20,305 | 4.78 | 62.38 | 41.30 |
| matched | 27.67 | 27.62–27.71 | 48.51 | 67.35 | 4.017 | 18,965 | 4.67 | 44.45 | 26.73 |
| compact | 27.34 | 27.28–27.38 | 61.83 | 68.00 | 3.888 | 18,774 | 4.42 | 22.95 | 10.42 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 92.472 | 2,425 | 9.16 | 86.08 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 8.709 | 26,188 | 13.77 | 55.89 | 0.00 |

## nominal-balanced

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 98.51 | 98.39–98.56 | 100.00 | 4.95 | 4.030 | 5,947 | 4.35 | 15.62 | 10.97 |
| shared-16 | 99.80 | 99.79–99.83 | 100.00 | 9.12 | 4.139 | 5,877 | 4.65 | 107.91 | 30.99 |
| shared-4 | 100.00 | 100.00–100.00 | 100.00 | 26.74 | 4.572 | 5,332 | 4.07 | 51.13 | 103.41 |
| isolated | 100.00 | 100.00–100.00 | 100.00 | – | 3.889 | 6,269 | 4.31 | 45.32 | 0.00 |
| packed | 100.00 | 100.00–100.00 | 100.00 | 81.13 | 4.451 | 5,477 | 5.49 | 160.25 | 31.12 |
| wide | 100.00 | 100.00–100.00 | 100.00 | 81.41 | 4.701 | 5,185 | 2.50 | 21.94 | 16.12 |
| matched | 100.00 | 100.00–100.00 | 100.00 | 81.48 | 4.017 | 6,069 | 4.46 | 199.63 | 29.29 |
| compact | 100.00 | 100.00–100.00 | 100.00 | 55.60 | 3.888 | 6,270 | 6.43 | 3019.18 | 13.54 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 11.260 | 2,165 | 5.57 | 3022.88 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 0.677 | 35,984 | 19.15 | 116.67 | 0.00 |

## nominal-skew

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 100.00 | 100.00–100.00 | 100.00 | 25.53 | 4.030 | 5,848 | 4.76 | 146.39 | 14.84 |
| shared-16 | 100.00 | 100.00–100.00 | 100.00 | 28.28 | 4.139 | 5,694 | 4.72 | 136.03 | 36.06 |
| shared-4 | 100.00 | 100.00–100.00 | 100.00 | 41.55 | 4.572 | 5,154 | 4.33 | 117.65 | 98.02 |
| isolated | 84.36 | 84.22–84.51 | 100.00 | – | 3.889 | 5,039 | 4.07 | 89.82 | 0.00 |
| packed | 100.00 | 100.00–100.00 | 100.00 | 95.63 | 4.451 | 5,295 | 4.22 | 159.30 | 27.53 |
| wide | 100.00 | 100.00–100.00 | 100.00 | 95.62 | 4.701 | 5,013 | 5.34 | 117.80 | 42.70 |
| matched | 100.00 | 100.00–100.00 | 100.00 | 95.85 | 4.017 | 5,867 | 2.55 | 27.39 | 14.75 |
| compact | 100.00 | 100.00–100.00 | 100.00 | 84.96 | 3.888 | 6,062 | 4.67 | 108.03 | 14.36 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 11.054 | 2,133 | 4.96 | 3025.33 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 1.076 | 21,914 | 18.28 | 85.08 | 0.00 |

## overlap phase 1

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 60.93 | 60.88–60.96 | 93.49 | 62.48 | 4.030 | 17,433 | 9.14 | 72.39 | 7.92 |
| shared-16 | 61.11 | 61.01–61.63 | 97.32 | 63.25 | 4.139 | 16,918 | 6.96 | 16.80 | 7.31 |
| shared-4 | 61.44 | 61.05–61.58 | 100.00 | 68.84 | 4.572 | 15,413 | 9.06 | 66.35 | 65.06 |
| isolated | 28.46 | 28.26–28.61 | 100.00 | – | 3.889 | 8,392 | 9.79 | 77.78 | 0.03 |
| packed | 71.63 | 71.54–71.67 | 100.00 | 98.17 | 4.451 | 18,509 | 10.00 | 80.01 | 20.17 |
| wide | 83.01 | 82.98–83.11 | 99.80 | 99.77 | 4.701 | 20,305 | 8.69 | 69.60 | 39.23 |
| matched | 66.26 | 66.22–66.36 | 98.20 | 99.93 | 4.017 | 18,965 | 10.71 | 69.73 | 19.44 |
| compact | 63.38 | 63.16–63.49 | 100.00 | 99.25 | 3.888 | 18,774 | 6.83 | 25.43 | 10.93 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 47.620 | 2,425 | 9.37 | 163.21 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 4.396 | 26,273 | 13.92 | 68.20 | 0.00 |

## overlap phase 2

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 9.35 | 9.33–9.42 | 35.26 | 63.12 | 4.030 | 20,041 | 4.25 | 60.36 | 11.77 |
| shared-16 | 9.83 | 9.78–9.91 | 42.96 | 64.15 | 4.139 | 19,574 | 3.94 | 24.80 | 22.53 |
| shared-4 | 12.32 | 12.21–12.35 | 77.18 | 68.78 | 4.572 | 18,417 | 4.19 | 64.20 | 76.45 |
| isolated | 26.69 | 26.59–26.90 | 99.86 | – | 3.889 | 16,150 | 3.78 | 61.15 | 0.00 |
| packed | 20.98 | 20.91–21.08 | 79.59 | 99.58 | 4.451 | 23,807 | 4.53 | 63.76 | 35.30 |
| wide | 10.32 | 10.28–10.39 | 53.09 | 99.91 | 4.701 | 22,772 | 4.45 | 48.24 | 45.75 |
| matched | 9.47 | 9.43–9.51 | 38.00 | 99.98 | 4.017 | 21,609 | 4.23 | 13.24 | 29.34 |
| compact | 11.03 | 10.98–11.08 | 67.92 | 99.82 | 3.888 | 21,952 | 4.32 | 17.39 | 11.25 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 92.472 | 2,466 | 9.16 | 107.70 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 8.709 | 26,188 | 13.77 | 55.89 | 0.00 |

## overlap phase 3

| Engine | Grant % | Range % | Protected % | Live / mapped % | Graph MiB | Debts/MiB | p99 µs | p99.9 µs | Sweep ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| shared | 6.91 | 6.81–6.95 | 16.31 | 8.21 | 4.030 | 6,300 | 4.25 | 25.40 | 8.20 |
| shared-16 | 6.59 | 6.58–6.70 | 10.93 | 8.34 | 4.139 | 6,256 | 4.32 | 63.82 | 24.85 |
| shared-4 | 7.24 | 7.15–7.38 | 22.23 | 12.45 | 4.572 | 6,412 | 4.52 | 54.43 | 104.94 |
| isolated | 25.58 | 25.46–25.74 | 93.04 | – | 3.889 | 16,134 | 3.97 | 66.20 | 0.04 |
| packed | 6.79 | 6.67–6.92 | 19.26 | 22.74 | 4.451 | 8,347 | 4.61 | 62.50 | 33.18 |
| wide | 6.08 | 5.91–6.14 | 7.13 | 22.32 | 4.701 | 7,878 | 4.88 | 62.38 | 57.18 |
| matched | 5.94 | 5.87–6.03 | 4.59 | 2.11 | 4.017 | 5,172 | 4.67 | 44.45 | 26.75 |
| compact | 6.37 | 6.17–6.51 | 12.63 | 4.91 | 3.888 | 5,894 | 4.42 | 22.95 | 10.42 |
| bucket4j | 100.00 | 100.00–100.00 | 100.00 | – | 133.505 | 1,959 | 7.50 | 33.79 | 0.00 |
| exact | 100.00 | 100.00–100.00 | 100.00 | – | 12.771 | 20,477 | 13.52 | 52.42 | 0.00 |
