---
layout: default
title: Use cases
---

# Use cases: admission before expensive work

Ratebraid is useful when a service needs to control **who may start work, how
often, and within whose share of capacity**. A request may have to satisfy
several overlapping constraints, even while its identity population changes
rapidly. The limiter lives inside the JVM, close to trusted business metadata.

These are deployment exemplars using the released 1.0.0 policy and facade
contracts, not customer case studies or measured production outcomes.
Rates and bursts are illustrative; each YAML block is an independent policy
file. Except where a member plan is specified, assume one long-lived,
standalone gate. For syntax and integration see
[getting started](GETTING_STARTED.md) and [policy reference](POLICY_REFERENCE.md).

## Choose a use case

| Situation | What to enforce | Where to put Ratebraid |
| --- | --- | --- |
| Password reset or OTP abuse | Route ceiling, trusted-class reserve, per-source/target limits | After cheap classification, before lookup, mail or SMS |
| Multi-tenant SaaS or marketplace | Service, tenant and account budgets in one decision | After identity resolution, before database or search work |
| Public search with high identity churn | Route cap and bounded per-client debt | Before expensive search/fan-out |
| Multi-region shared dependency | Non-overlapping member entitlements | In each participating JVM, before calls to the dependency |
| Outbound provider quota | Provider-wide and tenant-specific attempt limits | Before every actual outbound attempt |
| Live traffic vs background exports | Independent class reservations plus concurrency control | Before expensive work starts, in both execution paths |

## Keep account recovery available during anonymous saturation

**Problem.** An account-recovery endpoint has a finite downstream lookup and
notification budget. A source-address limiter alone cannot cap the sum of
requests from many sources; an undifferentiated route cap protects capacity
but lets all callers compete for the same permits.

**Policy.** Suppose recovery can sustain 1,000 starts/s and a burst of 200.
Reserve 800/s (burst 160) for a trustworthy verified recovery class and
200/s (burst 40) for everyone else. Add anonymous source and target limits
without introducing a shared budget that could consume the verified reserve.

```yaml
policies:
  - id: recovery-capacity
    limitPerSecond: 1000
    burst: 200
    match: {route: '/reset-password'}
    partition:
      attribute: trustedClass
      shares: {verified: 0.8, anonymous: 0.2}
      fallback: anonymous
  - id: anonymous-source
    limitPerSecond: 20
    burst: 20
    match:
      all:
        - route: '/reset-password'
        - attribute: {name: trustedClass, equals: anonymous}
    keyBy: [ip]
  - id: anonymous-target
    limitPerSecond: 0.1
    burst: 2
    match:
      all:
        - route: '/reset-password'
        - attribute: {name: trustedClass, equals: anonymous}
    keyBy: ['attribute:recoveryTarget']
```

The application must always emit `trustedClass` as either verified or anonymous
(default anonymous), based on authenticated, server-validated evidence such as
a trustworthy pre-existing device/session association. A claimed account name
is not verification. Missing/unknown class still uses the partition fallback,
but would not match the anonymous-only keyed rules; normalize it before the
check. Use a canonical, privacy-preserving target identifier derived by the
server, resolve source addresses only through trusted proxies, and preserve
non-enumerating responses. If there is no trustworthy class signal, use a shared
route limit and do not claim protected-user isolation.

| Offered steady demand (illustrative) | Verified maximum admits/s | Anonymous maximum admits/s |
| --- | ---: | ---: |
| Verified 300/s, anonymous 100/s | 300 | 100 |
| Verified 300/s, anonymous 40,000/s | 300 | 200 |
| Verified 900/s, anonymous 0/s | 800 | 0 |

These are upper bounds ignoring initial burst, keyed limits and collisions, not
predictions or guarantees of successful work. Unused lane capacity is not
automatically lent. Anonymous legitimate users can still be starved by
indistinguishable abuse, and compromised verified signals can exhaust the
verified lane. Add verified-specific target controls if necessary and enforce
notification abuse controls independently.

**Evidence and acceptance.** In the separate
[release lane replay](BENCHMARKS.md#protect-goodput-under-floods), with a synthetic
eligibility signal covering 95% of legitimate work, shared-only admitted 0.84%
of offered legitimate work; reserved lanes admitted 94.32%. With 0.5% abusive
eligibility leakage, shared/excess goodput fell to 51.24%. This is a synthetic
in-process comparison with different lane settings, not this YAML's result.
Measure actual recovery completions by class, leakage, notification saturation
and denied legitimate users; put WAF/network protection and resource bulkheads
around the application. See [anonymous goodput](ANONYMOUS_GOODPUT.md).

## Multi-tenant SaaS: enforce overlapping customer and resource limits

**Problem.** An orders API shares a database. There are thousands of tenants,
many accounts and many source addresses. Giving each tenant-account-source tuple
its own bucket neither caps tenant demand nor preserves a shared database cap.
Sequential independent checks may debit a tenant that is later denied.

**Policy.** Each request must satisfy the database budget (2,000/s), its tenant
budget (100/s) and its authenticated account budget (10/s). Use a unique
account identity across tenants (or canonical tenant-qualified account ID).

```yaml
policies:
  - id: order-store
    limitPerSecond: 2000
    burst: 400
    match: {route: '/orders/*'}
    keyBy: [policy]
  - id: order-tenant
    limitPerSecond: 100
    burst: 20
    match: {route: '/orders/*'}
    keyBy: ['attribute:tenant']
  - id: order-account
    limitPerSecond: 10
    burst: 5
    match: {route: '/orders/*'}
    keyBy: ['attribute:account']
```

An order read for tenant A/account 7 at an instant has these
illustrative whole-permit balances (no refill between rows):

| Attempt | Service before | Tenant A before | Account 7 before | Outcome | Balances after |
| --- | ---: | ---: | ---: | --- | --- |
| First | 3 | 2 | 1 | Admit | 2 / 1 / 0 |
| Second | 2 | 1 | 0 | Deny | 2 / 1 / 0 |
| Different account in A (one permit left) | 2 | 1 | 1 | Admit | 1 / 0 / 0 |

The second request cannot consume residual tenant or service capacity. The
third succeeds if its own account budget is available. An account cannot
mint a new tenant budget by switching routes within the match, and a tenant
cannot mint database capacity by adding accounts. Generic keyed debt may
conservatively deny more than the idealized balances shown.

Use one gate before database work for all relevant paths; set tenant/account
from authentication, never request headers alone. For Spring MVC the route
might be `/orders/{id}`, not `/orders/123`. Test the actual route mapping.
A tenant cap is a ceiling, not a guaranteed minimum or fair-queue weight:
enough other tenants can saturate the service. If business tiers need reserved
capacity, use bounded trusted-class partitions; if every tenant requires
durable, exact cross-replica entitlement or weighted scheduling, use a shared
quota or scheduling layer.

**Acceptance.** Replay cross-tenant hotspots and key churn, verify that denials
debit no other budget and measure each tenant's successful orders, collision
denials and database saturation. Compare against an exact same-policy oracle.
See [reference fidelity](BENCHMARKS.md#enforce-budgets-across-traffic-shapes) and
[Spring Boot integration](SPRING_BOOT.md).

## Public search: keep limiter state bounded under churn

**Problem.** A search service sees large populations of transient client
identities. Retaining exact state for every key can dominate heap; blindly
forgetting still-indebted keys can reissue burst. Capping individual clients
does not cap aggregate search cost.

```yaml
policies:
  - id: search-total
    limitPerSecond: 5000
    burst: 500
    match: {route: '/search'}
    keyBy: [policy]
  - id: search-client
    limitPerSecond: 1
    burst: 1
    match: {route: '/search'}
    keyBy: ['attribute:client']
```

Set `client` to a canonical server-recognized session or client identity;
missing identities share one fallback key. For example, if a representative
trace tolerates at most 250 conservative denials per million distinct keys,
trial the following rather than estimating solely from an exact-cache hit rate:

```java
var gate = Ratebraid.builder()
        .withConfig(Path.of("search-limits.yaml"))
        .withSketch(4, 131_072)
        .withShardCapacity(65_536)
        .build();
```

In the [release cardinality experiment](BENCHMARKS.md#bounded-high-cardinality-state),
one million synthetic distinct keys over 60 logical seconds (1/s, burst 1,
three independent JVMs per width) yielded:

| Width (depth 4) | Primitive arrays per active generic policy | Conservative denials per million |
| ---: | ---: | ---: |
| 65,536 | 6 MiB | 2,518–2,594 |
| 131,072 | 12 MiB | 190–221 |
| 262,144 | 24 MiB | 7–15 |

The separate search aggregate cap above changes the offered/admitted history;
these figures are not a forecast for the combined policy. The memory is an
array estimate, not total heap or RSS. The middle width met the illustrative
error budget in those trials only. Collision bias, hot residency, salt,
traffic distributions and rebase costs matter. Use exact state instead when
false denials are unacceptable and key lifetimes/memory can be managed safely.

**Acceptance.** Run representative churn plus returning and concentrated keys,
compare actual admissions against an exact oracle, measure resident heap/GC
and tails, and bound downstream concurrency independently. See
[tuning](TUNING_GUIDE.md#example-1-size-a-high-cardinality-policy).

## Multi-region: protect fixed entitlements without a quota RPC

**Problem.** A dependency has 1,000 starts/s and burst 100 for all callers.
There are two JVMs in Mumbai (`asia-south1`) and one in Delhi (`asia-south2`).
Giving every replica a full quota multiplies it by three; a shared store may
add a synchronous dependency and availability coupling.

```yaml
policies:
  - id: dependency
    limitPerSecond: 1000
    burst: 100
    match: {route: '/dependency/call'}
    keyBy: [policy]
```

```java
var plan = StaticQuotaPlan.weighted(Map.of(
        "asia-south1-node-0", 3L,
        "asia-south1-node-1", 3L,
        "asia-south2-node-0", 4L));
var gate = Ratebraid.builder()
        .withConfig(Path.of("dependency-limits.yaml"))
        .withStaticQuotaPlan(plan, memberId)
        .build();
```

| Member | Rate/s | Max burst |
| --- | ---: | ---: |
| Mumbai 0 | 300 | 30 |
| Mumbai 1 | 300 | 30 |
| Delhi 0 | 400 | 40 |
| **Total** | **1,000** | **100** |

The table shows nominal allocations (implementation rounds conservatively).
All members use the same immutable plan. They start empty by default and
must have unique, non-overlapping live identities. If Mumbai 0 is saturated
while Delhi offers 100/s, Mumbai 0 still gets at most its 300/s allocation;
Delhi retains its 400/s ceiling and unused quota can be stranded. A caller
present across members can consume each member's local portion of a keyed
budget; there is no single shared per-identity ledger.

**Failure drill.** Fence the old owner before starting a replacement with the
same identity; it must not recreate a full burst. A network partition between
members does not require a quota RPC for the static plan. A lost member loses
its share until the operator safely reassigns it. Do not add full-share replicas
or change policy/member plans independently during autoscaling. Ceiling changes
need coordination; optional authenticated leases can reduce or renew a grant
within its hard ceiling, not automatically borrow another member's entitlement.
Expiry denies admission.

**Acceptance.** Validate aggregate admission over intervals against the
configured rate/burst, restart and overlapping-identity controls, region-specific
goodput under a load shift, and unused capacity. If globally pooled utilization,
arbitrary rapid failover or a durable exact shared counter matters more than
isolated allocations, a shared quota service may be preferable.
See [production deployment](PRODUCTION_GUIDE.md#deployment-decision).

## Outbound calls: protect a partner API and contain noisy tenants

**Problem.** A shipping provider allows 100 request starts/s burst 20 for one
credential. Tenants sharing this credential should each be limited to 5/s burst
5, including retry attempts. A rate limit at inbound HTTP does not count fan-out,
background jobs or retries accurately.

```yaml
policies:
  - id: shipping-credential
    limitPerSecond: 100
    burst: 20
    match: {route: '/partner/shipping'}
    keyBy: [policy]
  - id: shipping-tenant
    limitPerSecond: 5
    burst: 5
    match: {route: '/partner/shipping'}
    keyBy: ['attribute:tenant']
```

Create a context with the server-selected logical operation
`/partner/shipping` and authenticated tenant. Check immediately before each
attempt to the partner, not only before the original user request.

```text
bounded Retry
    -> Ratebraid admission (credential AND tenant)
        -> CircuitBreaker / Bulkhead
            -> actual provider call
```

Use the [Resilience4j adapter](RESILIENCE4J.md#correct-decorator-ordering) to
decorate the actual attempt; configure admission rejection as non-retryable and
not an upstream breaker failure. Retrying transient upstream failures passes
through Ratebraid each time. In this ordering an open breaker or a full
bulkhead can conservatively consume an admitted token without a network call;
there is no atomic reservation across independent libraries. Apply the quota to
all users of the credential (including other processes, via a fenced static
plan if appropriate), leaving headroom for provider semantics.

**Acceptance.** Test retry and timeout scenarios, fan-out, quota denials and
provider-side 429s; measure actual outbound starts and successful work.
The provider may define a fixed calendar window, cost-weighted quota or
billing limit: a per-start token envelope is not equivalent. Use a durable
shared counter/accounting service for those requirements.

## Protect live work from batch exports

**Problem.** Live inventory reads and background exports use a shared storage
pool. If both consume the same rate budget, a bulk job can exhaust the
available start rate. If callers may run for very different durations, a
rate-only limit cannot cap occupied resources.

Use one logical route at the point both types of work begin, even if their
HTTP routes or worker entry points differ. The application sets `workClass`
from trusted execution context, not a user-specified priority.

```yaml
policies:
  - id: inventory-starts
    limitPerSecond: 500
    burst: 100
    match: {route: '/work/inventory'}
    partition:
      attribute: workClass
      shares: {live: 0.9, batch: 0.1}
      fallback: batch
```

This reserves 450 starts/s burst 90 for live work and 50/s burst 10 for batch.
At 50 starts/s if exports take 10 seconds, illustrative steady-state in-flight
export work is about 500 (arrival rate × average duration), not 50. Protect
storage connections/threads with separate class-aware concurrency limits
and a bounded durable job queue, with backpressure or defer/retry on denial.
Batch must not run after admission fails; direct worker paths must not bypass
the gate. Idle live headroom is not borrowed by batch automatically.

**Acceptance.** Run long exports with concurrent live traffic; measure
successful live operations, queue age, in-flight work and p99, not just admitted
starts. Use a fair scheduler if share lending, waiting guarantees or deadline
ordering is required. Experimental [local escrow](LOCAL_PERMIT_ESCROW.md) is
only for diagnosed contention *inside one JVM*, not scheduling or dynamic
regional quota sharing.

## Deployment checklist

- Define the resource whose work starts you are protecting and every ingress,
  background or retry path capable of starting it.
- Choose canonical aggregate keys, trusted identity dimensions, a feasible
  burst, and whether local standalone or fenced multi-member allocations apply.
- Check once per work start; lack of a matching policy allows. Keep one
  long-lived gate per quota owner and validate coverage before rollout.
- Protect the network, in-flight resources, waiting work and downstream
  failures with the appropriate separate mechanisms.
- Establish an exact same-policy replay, legitimate service-goodput and false
  denial targets, and same-hardware p99/p99.9/CPU/heap measurements. Canary and
  rehearse restarts and failures.

Next: [choose Ratebraid or an alternative](COMPARISON.md), [integrate a
gate](GETTING_STARTED.md), [tune](TUNING_GUIDE.md) and [operate in
production](PRODUCTION_GUIDE.md).
