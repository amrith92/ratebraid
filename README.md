# Ratebraid

**A composable admission-control engine with predictable resource consumption and formally grounded capacity guarantees.**

Ratebraid runs inside Java 17+ services and decides whether work may start.
A checkout request may need a permit from the service, its tenant and its
account. If even one of these independent budgets is exhausted, the request
is rejected without spending permits from the others.

| Principle | What it means |
| --- | --- |
| **Safety** | Never manufacture capacity or partially debit a budget-rejected transaction. |
| **Composition** | Enforce independent, overlapping resource constraints atomically. |
| **Predictability** | Bound state and control admission overhead under adverse workloads. |
| **Isolation** | Preserve capacity entitlements without synchronous distributed coordination on every request. |

These properties matter even with 100,000 identities or fewer. Efficient
storage and admission make the contract practical; speed alone is not the
reason to use Ratebraid.

![Ratebraid: one multi-budget decision, bounded exact and conservative storage, and isolated deployment entitlements.](docs/assets/ratebraid-architecture.svg)

For exact integer costs, persistent reservations and fenced ownership, see the
[experimental weighted ledger](docs/EXPOSURE.md) and [distributed escrow](docs/WEIGHTED_ESCROW.md) (source builds only).
The [payment and AI walkthroughs](docs/MISS_SUPPRESSION.md) show how to limit
repeated peer calls when a distributed budget runs out.
[Multi-peer escrow](docs/MULTI_PEER_ESCROW.md) collects partial contributions from a bounded group of donors.

## Get started

The documentation below targets **1.1.0**. Check the
[Maven Central artifact](https://central.sonatype.com/artifact/io.github.amrith92/ratebraid-api/1.1.0)
and [GitHub releases](https://github.com/amrith92/ratebraid/releases)
for publication status; use 1.1.0 once available.

```groovy
dependencies {
    implementation 'io.github.amrith92:ratebraid-api:1.1.0'
}
```

Declare the independent constraints in `limits.yaml`:

```yaml
policies:
  - {id: checkout, match: {route: '/checkout'}, keyBy: [policy], limitPerSecond: 500, burst: 100}
  - {id: tenant, match: {route: '/checkout'}, keyBy: ['attribute:tenant'], limitPerSecond: 50, burst: 10}
  - {id: account, match: {route: '/checkout'}, keyBy: ['attribute:account'], limitPerSecond: 5, burst: 2}
```

```java
var gate = Ratebraid.builder().withConfig(Path.of("limits.yaml")).build();
// context carries the canonical route and server-validated tenant/account IDs.
long retryNanos = gate.checkNanos(context);
if (retryNanos == 0) {
    // Start the work once.
} else {
    // Reject; retry delay is advisory.
}
```

See [getting started](docs/GETTING_STARTED.md) for a complete integration,
[policy reference](docs/POLICY_REFERENCE.md) for the schema, and
[production guide](docs/PRODUCTION_GUIDE.md) for trusted identities, safe
rollout and deployment modes.

## Where Ratebraid fits

| Exemplar | Admission constraints |
| --- | --- |
| [Authentication and identity](docs/USE_CASES.md#authentication-and-identity-platforms) | Issuer, organization, application and principal |
| [Account recovery](docs/USE_CASES.md#keep-account-recovery-available-during-anonymous-saturation) | Route capacity, source/target constraints and separately reserved trusted traffic |
| [Multi-tenant transactions](docs/USE_CASES.md#multi-tenant-saas-enforce-overlapping-customer-and-resource-limits) | Service, tenant and account |
| [Public search](docs/USE_CASES.md#public-search-keep-limiter-state-bounded-under-churn) | Expensive starts and bounded identity state |
| [Multi-region dependencies](docs/USE_CASES.md#multi-region-protect-fixed-entitlements-without-a-quota-rpc) | Non-overlapping local rate/burst entitlements |
| [Partner calls](docs/USE_CASES.md#outbound-calls-protect-a-partner-api-and-contain-noisy-tenants) | Outbound attempts including retries |
| [Live vs batch work](docs/USE_CASES.md#protect-live-work-from-batch-exports) | Class reservations, alongside concurrency limits |
| [Streaming ingestion](docs/USE_CASES.md#multi-tenant-streaming-ingestion) | Bounded-batch start rate, alongside broker quotas |

Public documentation from Okta, Stripe, GitHub, Cloudflare and Kafka illustrates
these [workload archetypes](docs/USE_CASES.md#workload-archetypes-in-production);
these are not Ratebraid deployments. For simple independent exact buckets,
fully pooled global quotas, queues or adaptive concurrency, a different tool
may be more appropriate. See [solution selection](docs/COMPARISON.md).

## What's new in 1.1.0

The ordinary limiter remains the default. The following features are explicit
opt-ins, with narrower applicability than the general policy API:

- Integer permit accounting, omission of provably redundant aggregate budgets,
  and a durable same-host ownership fence.
- Lifecycle-aware exact state, a bounded shared exact memory pool and
  staged multi-budget admission; reclaim expired storage without losing debt.
- Indexed overflow, exact quotient storage and compacting tags for static
  single-permit policies. For compacting tags, the one-argument selector now
  prefers shared exact placement; explicit direct and retry-aware selectors remain.
- Standalone pinned buckets and optional two-class clipped-refill reclamation.
  Reclaim only surplus refill, not reserved stored capacity.

Use the [advanced admission guide](docs/SOURCE_BUILD.md) and
[storage selection guide](docs/SOURCE_BUILD.md#choose-a-storage-mode) before
enabling a new backend. The [release notes](docs/RELEASE_1_1.md) explain
compatibility and evidence.

## Evidence, not just throughput

[Matched comparisons and raw results](benchmarks/matched/README.md) cover Bucket4j with Caffeine,
an exact map and a dense table. The [self-service pilot](benchmarks/matched/PILOT.md) lets a team
test its own limits offline and check whether the memory savings justify missed approvals.

[Admission Bench](https://github.com/amrith92/admission-bench) is a separate
public benchmark defining atomic service/tenant/account admission and
independent reference checks. Its [specification](https://github.com/amrith92/admission-bench/blob/main/SPEC.md)
and [results](https://github.com/amrith92/admission-bench/blob/main/RESULTS.md)
distinguish unsafe grants, missed reference approvals, other legal grants
and repeated refusals. On the pinned newer shared-exact configuration,
Ratebraid matched all 40 million decisions across repeated Twitter cache
replays with imposed policies; the synthetic returning-account case still
missed a median 23,765 of 100,000 offers. See [the measured comparison](docs/BENCHMARKS.md#shared-exact-placement).
Neither trace agreement nor faster rejection is equivalent to legitimate goodput.

The mathematical laws establish capacity conservation under specified
accounting and ownership assumptions. Java tests and bounded model checks
provide complementary evidence; this is not a complete JVM proof, a hard
latency bound, or an unconditional acceptance guarantee. A rate/burst cap
limits starts, not concurrent work, monetary cost or downstream success.
See [formal verification](docs/FORMAL_VERIFICATION.md) and
[benchmarks](docs/BENCHMARKS.md).

## Documentation

**[Documentation site](https://amrith92.github.io/ratebraid/)**

| Learn | Integrate | Evaluate |
| --- | --- | --- |
| [Concepts](docs/CONCEPTS.md) | [Getting started](docs/GETTING_STARTED.md) | [Comparisons](docs/COMPARISON.md) |
| [Use cases](docs/USE_CASES.md) | [Spring Boot](docs/SPRING_BOOT.md) | [Benchmark evidence](docs/BENCHMARKS.md) |
| [Algorithm and guarantees](docs/ALGORITHMIC_DESIGN.md) | [Resilience4j](docs/RESILIENCE4J.md) | [Admission Bench](https://github.com/amrith92/admission-bench) |
| [Formal verification](docs/FORMAL_VERIFICATION.md) | [Production guide](docs/PRODUCTION_GUIDE.md) | [Tuning](docs/TUNING_GUIDE.md) |
| [Advanced admission modes](docs/SOURCE_BUILD.md) | [Reference gateway](docs/REFERENCE_GATEWAY.md) | [Release notes](docs/RELEASE_1_1.md) |

## Build from source

```sh
./gradlew build
./gradlew :benchmarks:jmh
```

Library modules: core, API, optional Resilience4j and Spring Boot starter.
The reference gateway, examples, tests and benchmarks are source-tree modules,
not Maven Central libraries. See [maintainer release process](docs/RELEASING.md)
and [benchmark reproduction](benchmarks/README.md).
