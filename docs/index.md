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

![Ratebraid checkout admission: independent route, account and source budgets; rejection spends no permits. Bounded local state and optional traffic-lane and member capacity splits.](assets/ratebraid-architecture.svg)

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
- [Resilience4j](RESILIENCE4J.md) — outbound decorators, retries, circuit breakers and async handling.
- [Production guide](PRODUCTION_GUIDE.md) — rollout, metrics, quota modes, failure handling and operations.
- [Tuning guide](TUNING_GUIDE.md) — memory sizing, high-cardinality trade-offs and performance controls.

## Design and evidence

- [Benchmarks and visualizations](BENCHMARKS.md) — measured high-cardinality, exact-reference, isolation, allocation and escrow results.
- [Algorithm and guarantees](ALGORITHMIC_DESIGN.md)
- [Contended admission](CONTENDED_ADMISSION.md)
- [Traffic-shape experiments](TRAFFIC_SHAPES.md)
- [Anonymous goodput protection](ANONYMOUS_GOODPUT.md)
- [Adaptive local permit escrow](LOCAL_PERMIT_ESCROW.md)
- [Optional instruction-level profiling](PROFILING.md)
- [Allocation-aware admission](ALLOCATION_AWARE_ADMISSION.md)

The quota control plane is optional. Standalone and static-plan deployments remain fully local; leased allocation is an explicit integration mode with a hard local ceiling.
