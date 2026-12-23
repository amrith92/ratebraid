---
layout: default
title: Ratebraid
description: A composable admission-control engine with predictable resource consumption and formally grounded capacity guarantees.
---

# Ratebraid

**A composable admission-control engine with predictable resource consumption and formally grounded capacity guarantees.**

Ratebraid runs inside a Java service and decides whether work may start.
Imagine a checkout request that must fit within the service's overall
capacity, its tenant's allowance and the account's individual limit.
Each budget holds permits. If one runs out, the request is denied without
spending permits from the others.

| Principle | What it means |
| --- | --- |
| **Safety** | Never manufacture capacity or partially debit a transaction rejected by a budget. |
| **Composition** | Enforce independent, overlapping resource constraints atomically. |
| **Predictability** | Bound state and control admission overhead under adverse workloads. |
| **Isolation** | Preserve capacity entitlements without synchronous distributed coordination on every request. |

The foundation is useful at any scale where independent constraints must be
enforced together, even for a deployment with only 100,000 identities.
Bounded memory and efficient execution make the admission contract practical.
They are not prerequisites for needing it.

These are the admission contract and design objectives, not a claim of universally bounded latency or a fully proved Java implementation. Capacity guarantees rely on the configured rate/burst, trusted request context and valid, non-overlapping ownership. See [algorithm and guarantees](ALGORITHMIC_DESIGN.md)
and [formal verification](FORMAL_VERIFICATION.md).

![Ratebraid admission contract: safe all-or-none spending across independent budgets, predictable bounded state and isolated entitlements; source-build conservation, compilation and fencing.](assets/ratebraid-architecture.svg)

**Version note:** Maven Central's latest published release is **1.0.0**. Features marked *source build* are merged on `main` after that release; build from a pinned source revision to use them. See [source-build features](SOURCE_BUILD.md).

## Where it fits

Use Ratebraid when work must satisfy multiple independent rate and burst
constraints at the same time, or when capacity must remain isolated across
traffic classes and deployment members. A single simple limit may be better
served by an ordinary exact bucket.

- [Workload archetypes](USE_CASES.md#workload-archetypes-in-production) — public evidence from Okta, Stripe, GitHub, Cloudflare and Apache Kafka, with potential fits and boundaries.
- [Use cases](USE_CASES.md) — eight detailed exemplars, including identity, transactional APIs, public search, recovery, regional quotas, outbound calls, live vs batch and streaming ingestion.
- [Compare alternatives](COMPARISON.md) — understand when to use Ratebraid, an exact token bucket, a shared store, a gateway, or adaptive overload control.

## Start here

- [Concepts](CONCEPTS.md) — learn the four principles through rate, burst and composed budget examples.
- [Getting started](GETTING_STARTED.md) — installation, first policy, Java integration and examples.
- [Policy reference](POLICY_REFERENCE.md) — matchers, independent key dimensions, partitions and validation.
- [Spring Boot](SPRING_BOOT.md) — opt-in MVC auto-configuration and trusted request identity.
- [Reference checkout gateway (source build)](REFERENCE_GATEWAY.md) — live HTTP example with a fenced owner, shadow/enforce modes and metrics.
- [Source-build features](SOURCE_BUILD.md) — exact permit accounting, safe budget elimination and durable single-host ownership.
- [Resilience4j](RESILIENCE4J.md) — outbound decorators, retries, circuit breakers and async handling.
- [Production guide](PRODUCTION_GUIDE.md) — rollout, metrics, quota modes, failure handling and operations.
- [Shared exact placement](COMPACTING_TAG_INDEX.md#choosing-storage-for-returning-accounts) — configure staged burst-one storage and compare approval accuracy.
- [Tuning guide](TUNING_GUIDE.md) — budget memory, conservative denials and admission overhead.

## Design and evidence

- [Benchmarks and visualizations](BENCHMARKS.md) — evidence for safety, composition, predictability and isolation.
- [Algorithm and guarantees](ALGORITHMIC_DESIGN.md)
- [Formal verification](FORMAL_VERIFICATION.md) — audited Lean theorems and bounded TLA+ models.
- [Conservation ledger and compiler](CONSERVATION_REFINEMENT.md) — opt-in arithmetic, redundancy proofs and measured trade-offs.
- [Escrow synchronization](SYNCHRONIZATION.md) — experimental reclamation and work bounds.
- [Contended admission](CONTENDED_ADMISSION.md)
- [Traffic-shape experiments](TRAFFIC_SHAPES.md)
- [Anonymous goodput protection](ANONYMOUS_GOODPUT.md)
- [Adaptive local permit escrow](LOCAL_PERMIT_ESCROW.md)
- [Optional instruction-level profiling](PROFILING.md)
- [Allocation-aware admission](ALLOCATION_AWARE_ADMISSION.md)

The quota control plane is optional. Standalone and static-plan deployments remain fully local; leased allocation is an explicit integration mode with a hard local ceiling.
