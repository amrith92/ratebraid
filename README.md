# Ratebraid

**A composable admission-control engine with predictable resource consumption and formally grounded capacity guarantees.**

Ratebraid runs inside Java 17+ services and decides whether a request may start
work now. A checkout request may need capacity from the service, its tenant and
its account. Each has an independent budget of permits; every applicable budget
must allow the request before any of them is charged.

| Principle | What it means |
| --- | --- |
| **Safety** | Never manufacture capacity or partially debit a transaction rejected by a budget. |
| **Composition** | Enforce independent, overlapping resource constraints atomically. |
| **Predictability** | Bound state and control admission overhead under adverse workloads. |
| **Isolation** | Preserve capacity entitlements without synchronous distributed coordination on every request. |

These principles matter even with 100,000 identities or fewer. A service with
only a few hundred tenants may still need to protect several overlapping
resource limits, avoid wasting permits when one is exhausted, and maintain
separate allocations across replicas. Bounded memory and low admission cost
make that contract practical; they are not the contract itself.

These are the admission contract and design objectives, not a claim of universally bounded latency or a fully proved Java implementation. Capacity guarantees rely on the configured rate/burst, trusted request context and valid, non-overlapping ownership. See [algorithm and guarantees](docs/ALGORITHMIC_DESIGN.md)
and [formal verification](docs/FORMAL_VERIFICATION.md).

Start with [concepts](docs/CONCEPTS.md) or [exemplar use cases](docs/USE_CASES.md).
For simple exact buckets, fully pooled global counters, queueing or adaptive
concurrency, other tools may be a better fit. See the
[comparison and selection guide](docs/COMPARISON.md).

![Ratebraid admission contract: safe all-or-none spending across independent budgets, predictable bounded state and isolated entitlements; source-build conservation, compilation and fencing.](docs/assets/ratebraid-architecture.svg)

Install version 1.0.0 from Maven Central:

```groovy
dependencies {
    implementation 'io.github.amrith92:ratebraid-api:1.0.0'
}
```

See the [getting started guide](docs/GETTING_STARTED.md) and the [stable release](https://github.com/amrith92/ratebraid/releases/tag/v1.0.0).

**Using the current source tree?** The [source-build guide](docs/SOURCE_BUILD.md)
explains the merged opt-in conservation ledger, safe budget elimination, durable
single-host ownership fence and reference gateway. These features are not in the
published 1.0.0 artifacts. Released defaults are unchanged.

For burst-one accounts using staged compacting storage, start with
[shared exact placement](docs/COMPACTING_TAG_INDEX.md#choosing-storage-for-returning-accounts).
`withCompactingTagIndex(slots)` lets accounts borrow exact pages before
using tags. It matched all 40 million Twitter replay decisions under the
tested budgets. [See the synthetic misses and contention results](docs/BENCHMARKS.md#shared-exact-placement).

## Where Ratebraid fits

Choose Ratebraid for the admission semantics a workload needs, not a minimum identity count.
Publicly documented patterns at Okta, Stripe, GitHub, Cloudflare and Apache Kafka
illustrate the relevant production problems. See
[workload archetypes and supporting evidence](docs/USE_CASES.md#workload-archetypes-in-production)
for the mapping and differences in semantics (not Ratebraid deployments).

| Exemplar | What Ratebraid protects |
| --- | --- |
| [Identity / token issuance](docs/USE_CASES.md#authentication-and-identity-platforms) | Issuer, organization, application and principal budgets in one admission decision |
| [Password reset / OTP](docs/USE_CASES.md#keep-account-recovery-available-during-anonymous-saturation) | Finite route capacity and separately reserved trusted traffic |
| [Multi-tenant API](docs/USE_CASES.md#multi-tenant-saas-enforce-overlapping-customer-and-resource-limits) | Service, tenant and account quotas without partial debit |
| [Public search](docs/USE_CASES.md#public-search-keep-limiter-state-bounded-under-churn) | Search capacity and predictable limiter state under identity churn |
| [Multi-region dependency](docs/USE_CASES.md#multi-region-protect-fixed-entitlements-without-a-quota-rpc) | Non-overlapping rate/burst entitlements without a runtime quota service |
| [Partner API](docs/USE_CASES.md#outbound-calls-protect-a-partner-api-and-contain-noisy-tenants) | Outbound attempt budget, including retries |
| [Live vs batch](docs/USE_CASES.md#protect-live-work-from-batch-exports) | Trusted class start-rate isolation, alongside concurrency limits |
| [Streaming ingestion](docs/USE_CASES.md#multi-tenant-streaming-ingestion) | Bounded-batch start-rate budgets and local gateway entitlements alongside native broker quotas |

## Documentation

**[Read the documentation site](https://amrith92.github.io/ratebraid/)**

| Guide | Start here for |
| --- | --- |
| [Use cases](docs/USE_CASES.md) | Five production archetypes with primary sources, eight illustrative deployment examples with policies and trade-offs |
| [Compare alternatives](docs/COMPARISON.md) | Bucket4j, Guava, Resilience4j, gateways, quota stores and overload control |
| [Concepts](docs/CONCEPTS.md) | Safety, composition, predictability and isolation through a checkout example |
| [Getting started](docs/GETTING_STARTED.md) | Maven Central installation, Java integration, runnable examples |
| [Policy reference](docs/POLICY_REFERENCE.md) | YAML fields, matchers, independent keys and traffic-class reservations |
| [Production operations](docs/PRODUCTION_GUIDE.md) | Deployment modes, trusted metadata, rollout, metrics, troubleshooting |
| [Spring Boot starter](docs/SPRING_BOOT.md) | Opt-in auto-configuration and MVC admission |
| [Release process](docs/RELEASING.md) | Signed Maven Central publication and owner setup |
| [Resilience4j integration](docs/RESILIENCE4J.md) | Real 2.x decorators, retries, circuit breakers and async handling |
| [Tuning](docs/TUNING_GUIDE.md) | Resource budgets, precision and admission overhead trade-offs |
| [Compacting tag index](docs/COMPACTING_TAG_INDEX.md) | Optional staged storage for burst-one limits, with measured capacity, recovery and latency |
| [Retry-aware exact reserve](docs/COMPACTING_TAG_INDEX.md#retry-aware-exact-reserve) | Opt-in collision handling for accounts repeatedly refused under the same short tag |
| [Optimized reserve](docs/COMPACTING_TAG_INDEX.md#optimized-reserve) | Experimental opt-in with bucket clocks and protected retry hints |
| [Algorithm and guarantees](docs/ALGORITHMIC_DESIGN.md) | Capacity envelope, atomic composition, bounded state and quota ownership |
| [Benchmark visualizations](docs/BENCHMARKS.md) | Evidence against the four design principles, including adverse results |
| [Optional instruction profiling](docs/PROFILING.md) | Investigating JVM instruction hotspots |
| [Source-build features](docs/SOURCE_BUILD.md) | Fixed-point accounting, redundant budget elimination, fenced ownership |
| [Reference gateway](docs/REFERENCE_GATEWAY.md) | Runnable checkout gateway with shadow, enforcement and rollback modes |
| [Formal verification](docs/FORMAL_VERIFICATION.md) | Conservation laws, Lean proofs and bounded TLA+ models |
| [Conservation design](docs/CONSERVATION_REFINEMENT.md) | Fixed-point refinement and measured trade-offs |
| [Synchronization](docs/SYNCHRONIZATION.md) | Experimental worker reclamation and migration evidence |

## Guarantees and limits

- All matched policies and all of their independent budgets must admit a request. Admission
  is transactional: a budget rejection consumes no permits in any of its budgets.
- Each budget has a rate and burst. It does not acquire a new burst at a sketch rotation,
  promotion, or eviction. Cold collisions can cause conservative rejection; this is not
  an exact per-key limiter for an unbounded population.
- State is bounded per configured policy; policy-local stripes provide independent locks.
  This is a memory contract, not a hard wall-clock latency bound. Contention, rebase
  work and the number of selected budgets affect admission cost.
- Explicit quota shares bound local allocations of global rate and burst. Only a trusted
  allocator may change a leased share. Raw QPS is telemetry, not quota ownership.
- No claim of an exact cluster-wide cap without properly partitioned quotas, controlled
  membership and restart handling. This library does not authenticate or distribute leases.

## Quick start

```java
Ratebraid limiter = Ratebraid.builder()
        .withConfig(Path.of("config/limits.yaml"))
        .withSecret("replace-with-a-high-entropy-service-secret")
        .withShardCapacity(32_768)
        .build();

Ratebraid.RequestContext ctx = new Ratebraid.RequestContext() {
    public String ip() { return clientIp; }
    public String route() { return requestPath; }
    public Map<String, String> attributes() {
        return Map.of("account", authenticatedAccountId);
    }
};

RateLimitResult result = limiter.check(ctx);
if (!result.isAllowed()) {
    return Response.status(429)
            .header("Retry-After", String.valueOf(result.retryAfter().seconds()))
            .build();
}
```

Supply trusted request metadata: resolve IP through a configured trusted-proxy boundary,
use the application's canonical path, and obtain account/tenant IDs from verified identity.
Do not treat arbitrary client headers as authenticated identities. A random per-instance
secret is generated by default; supply a high-entropy stable secret if deterministic hashes
are required between processes. Hash format changed to canonical HMAC-SHA256.

## Compositional policies

Each matched policy has its own rate and burst. `keyBy` separates conditions from budget
identity. Each listed dimension is an **independent** budget, not a tuple.

```yaml
policies:
  - id: reset-route
    limitPerSecond: 1000
    burst: 100
    match: {route: '/reset-password/**'}
    keyBy: [policy]
  - id: reset-account
    limitPerSecond: 2
    burst: 4
    match: {route: '/reset-password/**'}
    keyBy: ['attribute:account']
  - id: reset-ip
    limitPerSecond: 20
    burst: 40
    match: {route: '/reset-password/**'}
    keyBy: [ip]
```

A request must pass all three. Rotating IPs or account IDs cannot mint more route-wide
capacity. Separate policies allow separate thresholds. Within a policy, e.g.
`keyBy: [ip, 'attribute:account']` creates two budgets at the same threshold, rather than
one budget per IP-account combination. `routeGroup` creates one budget per supplied
trusted group; missing dimensions receive their own shared fallback budget. Use a dedicated
policy for anonymous traffic if its allocation should differ.

Supported dimensions: `policy`, `ip`, `route`, `geo`, `routeGroup`, `attribute:name`,
`header:name`. Use `policy` for a route-wide budget and `route` only when the canonical
route value itself is the desired cardinality. Matchers support `all`, `any`, `not`,
IPv4/IPv6 CIDR, path globs, attributes, headers, geo and route groups.

All matching policies are enforced; `firstMatch` remains a legacy lookup helper, not
the enforcement contract. Policies without `keyBy` retain legacy matcher-derived tuples
for compatibility (bounded to 256 contexts); prefer explicit scopes for new deployments.
The YAML loader rejects invalid structures, duplicate IDs and unsupported fields. An
explicit empty policy list allows traffic; unmatched requests also allow. Explicitly
match and disable any routes that must deny by default; a blanket deny policy would
also deny otherwise allowed requests under all-match enforcement.

## Regional capacity isolation

The default is standalone admission. No quota service, network, gossip, or
external datastore is needed. For a deployment-wide budget, use a common immutable
weight plan with unique, non-overlapping JVM member identities. For example,
two Google Cloud regions in India (Mumbai: `asia-south1`, Delhi: `asia-south2`)
with region-prefixed member IDs:

```java
StaticQuotaPlan plan = StaticQuotaPlan.weighted(Map.of(
        "asia-south1-node-0", 30L,
        "asia-south1-node-1", 30L,
        "asia-south2-node-0", 40L));
Ratebraid gate = Ratebraid.builder()
        .withPolicySet(policies)
        .withStaticQuotaPlan(plan, "asia-south1-node-0")
        .build();
```

For a global rate of 1,000/s and burst of 100, the plan assigns roughly 300/s
and at most 30 burst tokens to each `asia-south1` member, and 400/s and
at most 40 burst tokens to the `asia-south2` member.
Rate and burst rounding is conservative. The plan starts with empty buckets by
default on each process start, preventing repeated restart bursts without storage;
lazy stripes inherit only the refill earned since the first observed request. `withQuotaShare(0.25)` is a simpler
manual alternative; use `withEmptyStart(true)` for conservative restart behavior.
Raw local or gossip QPS cannot expand any allocation. Membership changes require
non-overlapping assignments; do not run two live instances under the same identity.
These are example member IDs, not a cloud-provider dependency.

An optional allocator may reduce and renew grants within a preassigned hard ceiling.
It is not required by either standalone or static-plan deployments.

For adaptive grants without untrusted traffic controlling capacity:

```java
Ratebraid gate = Ratebraid.builder()
        .withPolicySet(policies)
        .withLeasedQuotaShare(0.25)
        .build();
// Only invoke after authenticating a fresh allocation from the control plane.
gate.limiter().installQuotaLease(0.20, 42, Duration.ofSeconds(30), System.nanoTime());
```

A grant cannot exceed the configured ceiling. Stale generations and invalid grants are
rejected. Missing/expired grants deny admission; there is no fallback to a full quota.
Rates retain fractional precision and integer bursts are floored; if the allocated burst
is below one, admission is disabled for that budget. Set sufficiently large global burst
or allocate an entire token to the intended instance. See the design for rollout caveats.

## Isolated traffic-class reserves

Replace an aggregate route budget with a partition if verified work needs guaranteed
capacity independent of an anonymous flood:

```yaml
policies:
  - id: reset-route
    limitPerSecond: 1000
    burst: 100
    match: {route: '/reset-password/**'}
    partition:
      attribute: trustedClass
      shares: {verified: 0.8, unverified: 0.2}
      fallback: unverified
```

Exactly one class is selected, and missing or unknown classes select the fallback.
Each class has a disjoint policy ledger; capacities sum to at most the original
rate and burst, subject to conservative rounding and per-JVM shares. Other
independent policies still apply. Never source the classification from an
unverified client header. An additional shared budget with a smaller capacity
can still starve verified requests, and an attacker who qualifies as verified can
consume that class's reserve. Idle capacity is not automatically lent across classes.

## Conservation and ownership (source build)

A gate can optionally count permits with integer arithmetic instead of
floating-point arithmetic (`withConservationLedger()`). If a complete set of
traffic lanes already enforces an aggregate's rate and burst, the compiler can
prove the aggregate is redundant and omit its physical debit
(`withBudgetElimination()`). Logical policies still apply. Neither option is
enabled by the ordinary builder by default.

When replacing a member on the same host, `ConservedOwner` rejects overlapping
owners and stale generations using a private durable epoch file and OS lock.
It starts empty; cross-host fencing and authenticated allocation remain the
operator's responsibility. The [reference Spring Boot gateway](docs/REFERENCE_GATEWAY.md)
exercises the fenced admission API, rollout modes and downstream work separately.
See the [source-build guide](docs/SOURCE_BUILD.md) for an example and limits.

## Low-allocation integrations

The regular facade uses a compiled admission plan and reuses request scratch.
Use `checkNanos(context)` to avoid allocating a denial result (zero means allowed;
positive values specify retry nanoseconds). A worker-owned admission session
can reuse scratch across requests. Trusted integrations with precomputed canonical
budget keys can bind budgets once and transactionally check a reusable batch.
See [allocation-aware admission](docs/ALLOCATION_AWARE_ADMISSION.md) for the ownership contract,
trade-offs, and benchmark procedure.

### Optional adaptive local escrow

For contended aggregate budgets, opt into JVM-local worker credits:

```java
Ratebraid gate = Ratebraid.builder().withPolicySet(policies)
        .withLocalEscrow(4, 16, true).build();
var session = gate.newAdmissionSession(workerIndex);
```

The worker fast path does not acquire a shared aggregate lock; idle credits and
future refill ownership are reclaimable locally. Mixed per-key and aggregate
budgets remain atomic; narrow burst budgets retain the exact shared scalar
unless explicitly overridden. The default limiter is unchanged. Escrow uses
its own monotonic admission clock, starts empty, and honors the static regional
share or current trusted lease. See [adaptive local escrow](docs/LOCAL_PERMIT_ESCROW.md)
for constraints, trade-offs, proof outline, and benchmark evidence.

## Building

```sh
./gradlew build
./gradlew test
./gradlew :benchmarks:jmh
```

Modules: `core` (engine and policy compilation), `api` (facade), `adapters:resilience4j`
(optional real Resilience4j 2.x functional decorators and compositional integration),
`adapters:spring-boot-starter` (optional Spring Boot MVC and non-web auto-configuration), `gateway` (source-build reference app), `examples`, `benchmarks`, and `test`.

See [algorithmic design](docs/ALGORITHMIC_DESIGN.md), [tuning](docs/TUNING_GUIDE.md),
[examples](docs/EXAMPLES.md), and [benchmark reproduction](benchmarks/README.md).

For the current source tree, see the [reference gateway](docs/REFERENCE_GATEWAY.md),
[formal verification](docs/FORMAL_VERIFICATION.md), and
[competitive benchmark protocol](benchmarks/COMPETITIVE.md).
