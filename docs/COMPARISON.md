---
layout: default
title: Comparison
---

# Choosing Ratebraid vs other limiters and admission controllers

Ratebraid is a composable admission-control engine with predictable resource
consumption and formally grounded capacity guarantees. Its central question
is whether work can start under every applicable resource constraint, not
which individual bucket implementation is fastest.

Compare solutions on four independent axes:

| Principle | Selection question |
| --- | --- |
| **Safety** | What prevents extra capacity from being created on rejection, eviction, expiry or ownership change? |
| **Composition** | If several independently keyed limits apply, can they all be charged or rejected in one decision? |
| **Predictability** | How does state and admission work scale with policy width, identity churn, contention and offered traffic? |
| **Isolation** | Can owners and traffic classes keep separate capacity entitlements without a synchronous distributed decision on each request? |

The answer matters even for a service with 100,000 identities, or fewer.
A multi-tenant service may need a database-wide budget, a tenant allowance and
an account cap regardless of how many keys it tracks. An exact state map may
be perfectly affordable at that scale; the question is still how to enforce
the constraints together, and what ownership model is required.

Ratebraid enforces fixed rate/burst budgets, not arbitrary resource costs or
in-flight resource occupancy. It bounds configured state, accepts conservative
denials for generic keyed budgets, and reserves fixed deployment shares rather
than automatically pooling unused capacity. No mechanism guarantees a better
p99 than every alternative. This guide compares contracts and deployment models.

The selection matrices describe the ordinary admission contract. The
[advanced admission guide](SOURCE_BUILD.md) describes 1.1.0 opt-in
conservation, storage selection, reclamation and same-host fencing.
For practical examples of overlapping constraints and local entitlement models,
see [workload archetypes in production](USE_CASES.md#workload-archetypes-in-production).
These are documented problem patterns rather than evidence of Ratebraid adoption
or equivalent enforcement semantics.

[Formal verification](FORMAL_VERIFICATION.md) grounds the capacity laws in
mathematical and bounded-model evidence without claiming a complete proof of
the runtime. See [concepts](CONCEPTS.md) and [use cases](USE_CASES.md).

## First choose the control objective

| Control | Question it answers | Typical unit |
| --- | --- | --- |
| Rate limiter | How often may this scope start work? | Requests/s, burst tokens |
| Shared quota/accounting | How much has this consumer used across owners or a billing window? | Global counters, units of cost |
| Concurrency limiter / bulkhead | How many requests may be in flight right now? | Outstanding requests, seats |
| Queue / scheduler | Which waiting request should start next? | Queue entries, deadlines, weights |
| Overload controller | Is the service or downstream graph able to absorb more work now? | Latency, completion feedback, congestion |
| Edge/WAF protection | Which traffic should reach application infrastructure at all? | Requests, connections, bytes, risk signals |

Ratebraid provides composed rate-based admission and statically partitioned
rate quotas: several rate constraints can govern one work-start decision. It can be combined with the other controls below. It is not durable usage accounting, in-flight tracking, a scheduler,
a downstream congestion feedback controller, or an edge security service.
Experimental adaptive worker escrow adjusts ownership of existing permits
inside a JVM, not the configured global entitlement.

## Decision matrix: rate limiters

The following descriptions refer to the indicated documented mechanisms, not
every optional plugin, custom extension or hosted offering.

| Solution | Main enforcement and state model | Composition and scope | When to prefer it |
| --- | --- | --- | --- |
| **Ratebraid** | In-process Java; conservative bounded keyed ledger and exact pinned aggregates. | Atomic independent budgets; fixed member ceilings or optional authenticated leases; no synchronous quota dependency. | Overlapping service/tenant/key constraints, controlled resource use and isolated entitlements, even at modest identity counts. Accept conservative false denials and potentially stranded regional quota. |
| [Bucket4j][bucket4j] | Java token buckets with integer arithmetic; local buckets or backed by external stores. | Multiple bandwidths in one bucket support simultaneous limits on that bucket's identity; distinct independently keyed buckets require an appropriate composition strategy. | Exact per-bucket state, multiple time scales, configurable refill/reservation behavior, external-store integrations or configuration replacement. Manage cardinality and retention. |
| [Guava RateLimiter][guava] | Local Java permits at a configured rate, with optional warm-up and waiting. | One limiter governs one logical resource; application manages identities and any cross-limiter transaction. | Simple outbound pacing or resource-level throttling with few scopes; no need for a policy compiler or sketch. |
| [Resilience4j RateLimiter][r4j] | In-JVM permissions per refresh cycle; in-memory named limiter registry. | Function decorators and configured waits; a registry alone is not an atomic transaction across independent identity scopes. | A modest number of dependencies/operations with straightforward rate limiting and the established resilience ecosystem. Ratebraid has [an adapter](RESILIENCE4J.md), not a drop-in registry replacement. |
| [Envoy local rate limiting][envoy-local] / [NGINX limit_req][nginx] | Proxy-local token buckets (Envoy) or shared-memory leaky-bucket processing (NGINX). | Configurable routes/descriptors or keys; NGINX can combine zones, Envoy can evaluate several descriptors. Do not assume general all-or-none debit semantics. | A language-neutral ingress policy, existing proxy infrastructure, or rejection before application CPU is spent. |
| [Envoy global rate limiting][envoy-global] / [Redis-backed limiter][redis] | Remote rate-limit service or shared counter/token state; Redis scripts can make a read/decide/update atomic. | Multiple descriptors or custom key composition; exact cross-owner semantics depend on backend, key placement and update/failure protocol. | Shared, work-conserving quotas across dynamic replicas, or independently managed centralized policy. Budget for network, store capacity and fail-open/fail-closed behavior. |
| [Kong rate limiting][kong] | Gateway plugins with local, clustered or Redis counter strategies (plugin-dependent). | Policy enforced at the gateway; accuracy and synchronization depend on the strategy and configuration. | Central gateway policy/consumer quotas across heterogeneous applications. |
| [Google Cloud Armor rate limiting][armor] | Managed edge policy; throttling or temporary bans by matched client keys. | Provider's policy and enforcement scope; separate from business-identity and transactional debit inside application. | Network-facing abuse mitigation, protecting application ingress before the JVM. Use with an application-level limit where needed. |

### Why independent budgets matter

Three caps on requests to the same service are not equivalent to one cap on
the combined key `(tenant, account, source)`:

| Enforcement choice | Semantics |
| --- | --- |
| A bucket per tuple | Each distinct combination has its own refill/burst. Does not enforce an aggregate across tuples. |
| Multiple bandwidths on one keyed bucket | All configured intervals constrain that key, e.g. 10/s and 100/min for one account. Useful and supported by Bucket4j. |
| Sequential checks of independently keyed buckets | Enforces each upper bound if every check is required, but a later denial can leave previously consumed permits unless an atomic protocol is used. |
| Ratebraid independent matched budgets | Check aggregate, tenant, account and source together; commit all unique selected permits or none. |

For example, if the aggregate has two permits, the tenant has one and the
account has zero, the request is denied and the balances stay 2 / 1 / 0.
This preserves scarce permits for requests that satisfy the full policy. It
does not guarantee every allowed request is admitted, because other budgets,
collision bias and competition still matter.

Envoy's local-descriptor documentation explicitly describes cases where a
denied request may also spend tokens from another descriptor. A custom
Redis transaction could implement the desired independent-scope semantics
on compatible keys; no claim is made that such semantics are impossible in
other products.

### Shared quota vs local entitlement

Consider three live JVMs sharing a 1,000/s budget. With Ratebraid static weights
3:3:4, the first two nominally have 300/s each and the third 400/s. If demand is
700/100/100 per second, use this comparison (steady state, ignoring bursts,
additional constraints and conservative loss):

| Model | Max aggregate starts/s at this demand | What happens |
| --- | ---: | --- |
| Three independently configured full quotas | 900 | Demand here fits, but aggregate can reach 3,000/s under higher demand. |
| Fenced static Ratebraid entitlements | 500 | 300 + 100 + 100; unused shares remain reserved. |
| Ideal single work-conserving shared quota | 900 | Uses available shared tokens, at the cost of an ownership/coordination mechanism. |

This is a capacity arithmetic example, not benchmark data. A shared quota
backend can be an excellent fit when utilization and elastic membership trump
local isolation. Ratebraid's fixed plan deliberately avoids cross-member
contention or a request-path quota dependency. It requires identical plans,
fenced ownership and conservative restarts. It has no built-in lease transport,
global state persistence or live transfer of hard ceilings; leases cannot raise
the configured ceiling. See [regional operations](PRODUCTION_GUIDE.md).

### Exact state vs bounded conservative state

A conventional exact-key architecture creates and manages bucket state for
each retained key. Expiry can safely reclaim a bucket when its debt has
fully recovered (and other retention/ownership requirements hold); deleting a
still-indebted key and recreating it full can violate the requested envelope.
Exact implementations and careful expiration are valid alternatives.

Ratebraid bounds generic state per policy rather than per observed key.
Collisions can reject legitimate requests; tuning reduces but cannot
eliminate that possibility for arbitrary workloads. A stable small key set
with strict exactness requirements and straightforward scopes may be a better
fit for a conventional exact bucket. If an exact alternative must cover several
independent budgets, validate its transaction and ownership semantics separately
from its memory footprint. An aggregate pinned budget is not approximate merely because generic
keyed ledgers are approximate. Check the actual [memory and precision
trade-off](BENCHMARKS.md#bounded-high-cardinality-state).

## Decision matrix: admission and overload control

| Solution | What it optimizes | Relationship to Ratebraid |
| --- | --- | --- |
| [Netflix concurrency-limits][netflix] / [Envoy adaptive concurrency][envoy-adaptive] | Outstanding work; adaptive limits informed by latency/congestion observations. | Complement. Use when request duration, dependency slowdowns or capacity drift dominate. A fixed rate cannot bound in-flight work without a duration bound. |
| [Resilience4j Bulkhead / CircuitBreaker][bulkhead] | Concurrent resource occupancy and avoiding unhealthy dependency calls. | Complement. Combine with attempt-level rate checks; denial from one mechanism is not a failure sample from another. |
| [Kubernetes API Priority and Fairness][apf] | Classified concurrency shares, bounded queues and fair dispatch across flows in the Kubernetes API server. | An example of scheduler-level control, not a general Java rate limiter. Prefer analogous scheduling if queue isolation and fairness are the real requirements. |

For instance, 100 admitted starts/s at 50 ms average duration imply about five
concurrent requests at steady state; if latency rises to two seconds, about 200
can be outstanding at the same rate. Concurrency control protects a resource
during this slowdown; rate admission still enforces per-tenant or total starts.
Neither replaces the other. An adaptively reduced concurrency limit is not a
customer usage quota.

A common defense-in-depth deployment:

```text
Client traffic
    |
Edge / gateway: network, generic source or route protection
    |
Authentication and cheap trusted classification
    |
Ratebraid: one scoped arrival-admission decision
    |
Bulkhead / bounded queue: in-flight and waiting resources
    |
Circuit breaker / downstream controller: health and feedback
    |
Expensive work or dependency
```

Place the rate gate at the real work-start boundary. A scheduler may instead
check when dispatching; retries and alternate execution paths must not skip
the relevant admission check. Separate controls are not one atomic
transaction: ordering affects conservative permit consumption, latency and
which failure signals are observed.

## When NOT to deploy Ratebraid

- Just a few straightforward limits with no need for atomic composition or
  isolated ownership, especially on stable keys: start with a simple exact
  limiter rather than introducing sketch tuning.
- Exact durable, globally shared counters, billing-grade integer usage,
  multi-permit/variable-cost requests, calendar-window quotas or an externally
  enforced business contract that cannot tolerate approximation or restart loss.
- A fully pooled cap across autoscaling processes with automatic safe share
  migration; use a quota owner/store or allocator with the required consistency
  and failure model.
- Waiting for a future permit, guaranteed fair scheduling, queue management or
  deadline-aware prioritization. Ratebraid's positive retry delay is advisory.
- Bot detection, network-level DDoS protection, TLS cost, in-flight capacity
  or end-to-end downstream overload adaptation by itself.

## Demonstrated results

The following results are from the published Ratebraid 1.0.0 experiments;
the scope and limitations of each measurement are part of its interpretation.

| Principle | Ratebraid 1.0.0 evidence | Interpretation |
| --- | --- | --- |
| Safety and composition | [12 synthetic traffic shapes, 72 combinations](BENCHMARKS.md#enforce-budgets-across-traffic-shapes); no unsafe admits observed, minimum per-class oracle fidelity 99.68%. | Tests safety against the configured policies, not legitimate success or an arbitrary-workload proof. |
| Isolation | [Static member/class reservations](BENCHMARKS.md#protect-goodput-under-floods) maintained verified legitimate admissions under anonymous flood in the tested model. | Depends on trusted eligibility; anonymous goodput was low and classification leakage hurt results. |
| Predictability (state) | [1M distinct keys](BENCHMARKS.md#bounded-high-cardinality-state), 190–221 conservative denials at depth 4, width 131,072; 12 MiB estimated primitive arrays per generic policy. | Demonstrates a memory/false-denial trade-off in three sampled synthetic runs; not a bound on all keys or full heap. |
| Predictability (operation cost) | [Matched JMH against Ratebraid's own archived baseline](BENCHMARKS.md#reduce-admission-overhead). | Short one-fork cases, with no denials; unique-key p99.9 regressed from 24.10 to 34.33 µs. |
| Predictability (local reclaim) | [Experimental JVM-local escrow](BENCHMARKS.md#reduce-local-contention-without-stranding-capacity) improved tested skewed-worker goodput. | Reclaim can be expensive; a separate forced-reclaim case had 42.69 µs p99. Not a universal throughput or tail claim. |

The 1.1.0 [measured evidence](BENCHMARKS.md#source-build-evidence) extends
the conservation checks, bounded lifecycle storage, staged admission and
reclamation. The [Admission Bench 0.2 specification](https://github.com/amrith92/admission-bench/blob/main/SPEC.md)
compares service/tenant/account transactions in several languages and
storage architectures:

| Approach | Demonstrated in Admission Bench |
| --- | --- |
| Exact Java map and preindexed dense deadline table | Matched all eight million decisions. Dense indexing assumes a precomputed ID dictionary. |
| Bucket4j + Caffeine | Matched all eight million with a benchmark-owned serialized transaction wrapper; independent checks alone are not atomic. |
| Redis Lua | Matched all eight million with one script reading all budgets and writing only on success; no TTL or eviction in this test. |
| Go transition / native Go PostgreSQL | Transition control matched eight million under an in-process wrapper; native strict atomic batches matched 8,192 separately scored prefix events. |
| Ratebraid retry-aware tags | Older configuration missed 6,919–7,387 reference approvals across five cluster 006 placements; no unsafe grants observed. |
| Ratebraid shared exact placement | Newer configuration matched all 40 million repeated Twitter decisions in a separate study; synthetic returning offers still suffered conservative denials. |

[Full benchmark results](https://github.com/amrith92/admission-bench/blob/main/RESULTS.md)
and [newer shared-placement study](BENCHMARKS.md#shared-exact-placement).
The protocols differ in state, transaction wrapper and deployment semantics;
logical-time replay establishes decision behavior, not external-store latency
or cross-library speed. Ratebraid's storage and local ownership are useful
where these constraints matter; the exact alternatives are valid choices.

See [benchmark data and reproduction](BENCHMARKS.md) for configurations,
methodology and observed results, including adverse ones.

## Sources for alternative contracts

Primary project documentation (comparison reviewed 21 December 2026; Bucket4j
reference pinned to 8.14.0, other links may evolve):

- [Bucket4j reference: multiple limits, refill strategies, distributed facilities][bucket4j].
- [Guava RateLimiter Javadoc][guava].
- [Resilience4j RateLimiter][r4j] and [Bulkhead][bulkhead].
- [Envoy local rate limit][envoy-local], [global rate limit][envoy-global] and
  [adaptive concurrency][envoy-adaptive] filter documentation.
- [Kong Gateway rate limiting strategies][kong].
- [NGINX request rate limiting module][nginx], [Redis rate limiter][redis]
  and [Google Cloud Armor rate limiting overview][armor].
- [Netflix concurrency-limits implementation/design README][netflix].
- [Kubernetes API Priority and Fairness documentation][apf].

[guava]: https://guava.dev/releases/32.0.1-jre/api/docs/com/google/common/util/concurrent/RateLimiter.html
[kong]: https://developer.konghq.com/gateway/rate-limiting/strategies/
[bucket4j]: https://bucket4j.com/8.14.0/toc.html
[r4j]: https://resilience4j.readme.io/docs/ratelimiter
[bulkhead]: https://resilience4j.readme.io/docs/bulkhead
[envoy-local]: https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/local_rate_limit_filter
[envoy-global]: https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/rate_limit_filter.html
[nginx]: https://nginx.org/en/docs/http/ngx_http_limit_req_module.html
[redis]: https://redis.io/docs/latest/develop/use-cases/rate-limiter/
[armor]: https://docs.cloud.google.com/armor/docs/rate-limiting-overview
[netflix]: https://github.com/Netflix/concurrency-limits/blob/main/README.md
[envoy-adaptive]: https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/adaptive_concurrency_filter
[apf]: https://kubernetes.io/docs/concepts/cluster-administration/flow-control/
