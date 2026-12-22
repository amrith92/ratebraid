# Paired retry reserve experiments

Use Linux, JDK 21, Python 3.10+, a full Git checkout with the parent of
this change and the project Gradle wrapper. Run from this folder.
Each run creates its own fresh directory. Delete it after collecting results.
The seeded overlays replace only random salt generation in the storage
tiers. The new builder is selected only for the optimized arm.

* `bash run.sh small` runs two reversed orders at 1M and 10M. Warm a
  throwaway limiter, reset the streams and request collection before the
  measured trial. Check collection counts in the logs. Compare pass 1 within
  each seed and order. Timestamps in the workload are virtual.
* `bash run.sh repeat` adds six pairs per seed at 1M with synchronous compilation,
  a fixed 512 MiB heap and a balanced order. Check GC and compilation in the logs.
* `bash run.sh large` replays 100M original names twice with each salt and
  compares returning decisions by account. Additional names fill the shortfall
  after scoring. All scored decisions are timed. The control runs first.
  Premature and immediate probes use a stride of 64.
* Clone amrith92/admission-bench at `d79ea3dd0ab136729679fae6cf5a0476b68d01cb`
  in a separate, clean, disposable directory. Export its absolute path as
  ADMISSION_BENCH. The following two commands fetch upstream inputs and
  build the upstream harness. Run them sequentially.
* `bash run.sh twitter` checks source hashes and compares two independent
  ordered event digests. Replay four million cache operations under primary,
  tight and additional mixed synthetic limits, then pace cluster006 separately.
  Keep missed reference grants, extra grants and illegal grants distinct.
  These workloads are neither production quotas nor equal-memory comparisons.
* `bash run.sh capacity` repeats cluster006 with 16,384, 32,768 and 65,536
  positions and counts committed spills. This single-thread instrumentation
  is for diagnosis only. Discard its timings.

The pacing warm-up consumes a separate limiter's salts. Compare arms
within a mode. Never interpret the inferred subsecond schedule as observed
arrival times. The fallback stream uses the chosen seed plus 1979.
