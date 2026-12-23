# Ratebraid 1.1.0

[Publication status on Maven Central](https://central.sonatype.com/artifact/io.github.amrith92/ratebraid-api/1.1.0) · [GitHub releases](https://github.com/amrith92/ratebraid/releases)

1.1.0 extends the safety and composition foundation of 1.0.0 with more
precise conservation, bounded lifecycle state and additional local
admission strategies. It is not a claim that every new strategy is faster.

## What changed

| Change | Where to start |
| --- | --- |
| Integer conservation ledger, redundant-budget compiler, fenced same-host ownership (#31, #32, #35) | [Advanced admission](SOURCE_BUILD.md) |
| Lifecycle-aware exact-first storage, shared bounded pool, segmented pages, staged and indexed expiry (#46, #47) | [Storage selection](SOURCE_BUILD.md#choose-a-storage-mode) |
| Standalone pinned bucket and atomic reclaim of surplus class refill (#48) | [Pinned API](CONTENDED_ADMISSION.md#standalone-pinned-bucket), [reclaim policy](POLICY_REFERENCE.md#reclaim-unused-refill) |
| Exact quotient binding and compacting tag spill (#49, #50) | [Quotient storage](QUOTIENT_STORAGE.md), [tag index](COMPACTING_TAG_INDEX.md) |
| Retry-aware reserve and optimized bucket clocks/hints (#51, #52) | [Retry-aware storage](COMPACTING_TAG_INDEX.md#retry-aware-exact-reserve) |
| Shared-exact-first compacting selection and contention refinements (#53) | [Measured comparison](BENCHMARKS.md#shared-exact-placement) |

The reference Spring Boot gateway is a source-tree example, not a Maven
Central module. Four published library modules are core, API, Resilience4j
adapter and Spring Boot starter. Java 17+ remains the minimum.

## Upgrade and choose modes

Ordinary builder defaults remain unchanged; new algorithms are opt-in.
The one-argument core `withCompactingTagIndex(slots)` uses shared exact
placement, equivalent to `withCompactingTagIndex(slots, false)`. Explicit
direct and retry-aware configurations retain their behavior. Revalidate
any custom storage configuration and retry expectations. Ratebraid
does not migrate outstanding state between independent process instances
or storage backends. Preserve debts or wait for them to recover under
exclusive ownership; start fixed-share replacements empty. Reclamation
changes a class from a hard ceiling to a reservation, so enable it only
if that is the desired policy.

## Demonstrated results

The [1.1.0 evidence](BENCHMARKS.md#source-build-evidence) includes
formal checks, reference-oracle replays, bounded concurrent histories
and storage experiments. The shared-exact-first compacting configuration
matched all 40 million Twitter replay decisions across policies and repeated
placements, while the synthetic returning workload still missed approvals.
The p99 impact was mixed across workload and runner. The 100M live-debt
experiments use supplied timestamps, not a production sustained arrival SLA.

[Admission Bench](https://github.com/amrith92/admission-bench) publishes a
[portable specification](https://github.com/amrith92/admission-bench/blob/main/SPEC.md)
and [cross-implementation results](https://github.com/amrith92/admission-bench/blob/main/RESULTS.md).
See [comparison](COMPARISON.md) for the semantic and experimental boundaries.
See [formal scope](FORMAL_VERIFICATION.md) for what is proved versus tested.

For the full list of commits, see [changes since v1.0.0](https://github.com/amrith92/ratebraid/compare/v1.0.0...v1.1.0) once the release tag exists.
