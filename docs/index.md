---
layout: default
title: Ratebraid
description: Production documentation for Ratebraid.
---

# Ratebraid

Ratebraid is a Java 17+ library that decides whether a request may start work
now. Imagine a checkout service where every request must fit within both the
service's overall capacity and the account's individual limit. If either limit
is reached, the request is denied without spending permits from the other.

The library runs inside your application, can handle many changing identities
with bounded memory, and can split a shared quota across application instances.

![Ratebraid checkout admission: independent budgets, atomic decisions, bounded local state and capacity isolation; source-build options for fixed-point accounting, redundant-budget elimination and fenced ownership.](assets/ratebraid-architecture.svg)

**Version note:** Maven Central's latest published release is **1.0.0**. Features marked *source build* are merged on `main` after that release; build from a pinned source revision to use them. See [source-build features](SOURCE_BUILD.md).

## Where it fits

Protect a scarce resource before work starts, while enforcing independent
constraints on the service, tenant, account, source or traffic class. The
transaction either spends all required permits or none.

- [Use cases](USE_CASES.md) — six detailed exemplars, from account recovery and multi-tenant APIs to regional quotas and background work.
- [Compare alternatives](COMPARISON.md) — understand when to use Ratebraid, an exact token bucket, a shared store, a gateway, or adaptive overload control.

## Start here

- [Concepts](CONCEPTS.md) — understand rate, burst, independent budgets, bounded state and quota isolation.
- [Getting started](GETTING_STARTED.md) — installation, first policy, Java integration and examples.
- [Policy reference](POLICY_REFERENCE.md) — matchers, independent key dimensions, partitions and validation.
- [Spring Boot](SPRING_BOOT.md) — opt-in MVC auto-configuration and trusted request identity.
- [Reference checkout gateway (source build)](REFERENCE_GATEWAY.md) — live HTTP example with a fenced owner, shadow/enforce modes and metrics.
- [Source-build features](SOURCE_BUILD.md) — exact permit accounting, safe budget elimination and durable single-host ownership.
- [Resilience4j](RESILIENCE4J.md) — outbound decorators, retries, circuit breakers and async handling.
- [Production guide](PRODUCTION_GUIDE.md) — rollout, metrics, quota modes, failure handling and operations.
- [Tuning guide](TUNING_GUIDE.md) — memory sizing, high-cardinality trade-offs and performance controls.

## Design and evidence

- [Benchmarks and visualizations](BENCHMARKS.md) — measured high-cardinality, exact-reference, isolation, allocation and escrow results.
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
