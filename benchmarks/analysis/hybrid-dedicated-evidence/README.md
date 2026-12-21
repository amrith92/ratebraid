# Lifecycle hybrid v1: dedicated validation

Candidate pin: `0e4fdcaa255ccd9dc7cf7d000720c9790ab78de7`.
Completed 2026-12-21 on a dedicated Scaleway EM-B112X-SSD in Paris,
Intel Xeon E5-2620 v3 (two sockets, six physical cores each, SMT),
Ubuntu 24.04 and OpenJDK 21.0.13.1. Same-socket physical-core affinity;
fresh warmed JVM forks and Serial GC; separate reachability graph
instrumentation. Virtual offered arrival time and coordinated waves,
not an open-loop HTTP load test. The private lab archive contains all
per-fork commands, GC/safepoint logs, RSS, host and stdout; the
published CSVs are its original metric rows. The rental and temporary
SSH key were deleted, with the cleanup controller confirming no run
resources remain. No later candidate is represented by these data.

118 timing forks, 26 graph forks, 30 coordinated-wave forks:
206,640,000 offered attempts; no observed unsafe grants. These are
not independent safety trials. Three seeds at scale four, five at
scale one, one graph per configuration/condition. Matched-seed
intervals describe the traces, not a population-level SLO.

* At recovery 64s and scale 1, wide hybrid has 100% aggregate
  utility (15.604 MiB graph), whereas the original sketch has 55.45%
  (14.426 MiB). Fixed exact (16.001 MiB), shrinkable exact (16.001 MiB)
  and dynamic FIFO (20.001 MiB) all have 100% utility and substantially
  lower p99. Bucket4j+Caffeine has 100% utility and 167.535 MiB.
* The short recovery variant favors dynamic exact (3.001 MiB
  pressure graph) over the wide hybrid (15.604 MiB).
* At scale 4, wide hybrid serves 37.43% of oracle grants and 3.82%
  of oracle late-good grants versus 41.10% and 0% for fixed exact.
  Dynamic FIFO serves 100% with an 80.001 MiB pressure graph.
* Across four-worker coordinated waves, wide hybrid achieves
  540,129 attempts/s versus the wide fixed exact 787,697 attempts/s
  at matched aggregate grants. Hybrid p99 is 106.19 us versus
  16.17 us for fixed exact, while its measured p99.9 is lower.
  No broad latency superiority follows.

The evidence supports bounded-state safety and improvement over the
previous sketch; it does not establish a performance or utility
advantage over the strongest lifecycle-aware exact controls.
