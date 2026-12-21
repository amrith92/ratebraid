---
layout: default
title: Use cases
---

# Use cases: admission before expensive work

Every service has a limit to the amount of work it can safely start: a database
has finite throughput, an SMS provider has a quota, and a search engine has
limited processing capacity. Ratebraid answers a straightforward question
**before that work begins: should this request be allowed now, under every
applicable constraint?**

The exemplars show safety (keep capacity conserved), composition (one decision
across independent budgets), predictability (control admission resources under
stress), and isolation (protect reserved capacity). A very large identity set is
one workload characteristic, not a prerequisite. Rate and burst are the units of
capacity in these examples.

A few ideas appear throughout these examples:

- A **budget** limits how often work can start. A rate of 10/s replenishes
  ten permits per second; a burst of 20 allows up to 20 immediate starts
  from a full budget. Each admitted request spends one permit.
- A **policy** describes which requests use a budget and who shares it.
  A service-wide budget is shared by everyone; a per-account budget is
  separate for each account.
- If more than one budget applies, the request must pass them all. If any
  cannot afford the request, Ratebraid denies it without charging the
  others. This is called **atomic admission**.
- Sometimes a group of requests needs capacity that other groups cannot
  consume. A **partition** splits one budget into separate shares.

The library runs inside your Java application (a **gate** in the examples).
Each YAML block is a separate configuration for one long-lived gate, unless
a multi-member deployment is explicitly shown. Numbers are illustrative,
using the released 1.0.0 policy and API contracts, not customer results.
The optional [source-build features](SOURCE_BUILD.md) extend these same
patterns without changing the released defaults.

The examples introduce the policy fields as they are needed. See
[concepts](CONCEPTS.md) for more detail or
[getting started](GETTING_STARTED.md) for an executable integration.

## Choose a use case

| Situation | What to enforce | Where to put Ratebraid |
| --- | --- | --- |
| Password reset or OTP abuse | Keep known, trusted users productive during a flood of other requests | Before account lookup, email or SMS |
| Multi-tenant SaaS or marketplace | Limit total database use and each customer's use | After identifying the customer, before database work |
| Public search with many changing client IDs | Limit overall search work without storing a bucket for every visitor forever | Before running a search |
| Multi-region shared dependency | Split one service-wide quota safely across servers | In each participating JVM, before the dependency call |
| Outbound provider quota | Include every call and retry in a shared partner quota | Before the outbound attempt |
| Live traffic vs background exports | Keep background work from taking all live capacity | Before either type of work begins |

## Keep account recovery available during anonymous saturation

**The problem.** An account-recovery endpoint sends password-reset emails or
SMS messages. Suppose the system can safely begin 1,000 recovery requests per
second. Limiting each IP address helps when one caller sends too much traffic,
but it does not limit the total from many different addresses. A single shared
limit of 1,000/s protects the system, but a flood can use all of it before a
legitimate user gets a chance.

**Step 1 — Give each group its own capacity.** Suppose your application can
recognize some recovery attempts from a previously established, securely
validated device or session. Call those requests `verified`; call all the
remaining requests `anonymous`. These are labels chosen by your application,
not a judgment that a person is good or bad. Someone who simply enters an
account name has not proved that they own the account.

The application passes its chosen label to Ratebraid as a request attribute
named `trustedClass`. An attribute is just a named value attached to the
request context. Ratebraid uses it to choose one of two separate budgets
(also called **traffic lanes**):

| Group | Rate | Burst |
| --- | ---: | ---: |
| Verified recovery | 800/s | 160 |
| Anonymous recovery | 200/s | 40 |
| Total | 1,000/s | 200 |

A request spends capacity from its own lane, not the other one. The division
is called a partition. It means that anonymous requests cannot use the
verified lane, even when their own lane is full.

**Step 2 — Add narrower limits for anonymous requests.** The route-wide
partition protects the service; two smaller budgets reduce repeated work
against the same source or recovery target. A *source* is the caller's IP
address. A *target* is the account that the caller is trying to recover,
not necessarily an account the caller owns.

- Limit each anonymous source to 20 requests/s (burst 20).
- Limit each anonymous recovery target to 0.1 requests/s (burst 2), which
  replenishes one permit every ten seconds. This restricts repeated attempts
  directed at the same account.

All applicable budgets must agree before starting work. Here is the complete
configuration. The `partition` selects the group; `match` selects which requests
a rule applies to; `keyBy` says whether the budget is shared or belongs to each
source or target.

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

**What happens to an individual request?** A caller with no verified session
asks to reset an account. The application marks the request anonymous, supplies
the caller's IP and an account identifier, then calls Ratebraid. The recovery
work begins only if the anonymous lane, source budget and target budget all
have a permit. If the target budget is empty, none of the three is charged.

A request with a verified class label uses the verified lane instead. In this
example it does not match either anonymous-only rule.

**A note on integration.** The application, not Ratebraid, determines which
class a request belongs to. Before calling the limiter:

| Request value | How the application supplies it |
| --- | --- |
| `trustedClass` | Set to `verified` only after validating a trustworthy pre-existing device/session association on the server; otherwise explicitly set `anonymous`. A missing or unexpected label falls into the anonymous partition but would not match the two rules requiring an exact anonymous label. Always normalize it first. |
| `recoveryTarget` | Derive a stable, opaque identifier from the normalized recovery target on the server, using a privacy-preserving transformation (for example, a secret-keyed hash). Equivalent account identifiers should use the same budget; avoid exposing raw identifiers in logs or metrics. |
| Client IP | Use the remote address or forwarded address supplied by an explicitly trusted proxy; do not trust a client-supplied forwarding header. |

Keep the recovery response generic so that callers cannot learn whether an
account exists. If your application cannot reliably distinguish a verified
class, use a single shared route limit instead: Ratebraid cannot infer who
deserves the protected lane.

**Step 3 — See how the capacity split works.**

| Offered steady demand (illustrative) | Verified maximum admits/s | Anonymous maximum admits/s |
| --- | ---: | ---: |
| Verified 300/s, anonymous 100/s | 300 | 100 |
| Verified 300/s, anonymous 40,000/s | 300 | 200 |
| Verified 900/s, anonymous 0/s | 800 | 0 |

The table shows upper bounds on admitted starts at a steady rate, not
predictions of successful recovery. It leaves out short bursts, additional
source/target limits and possible conservative denials. Notice that the third
row admits at most 800 verified requests/s even when the anonymous lane is
idle: unused capacity is not automatically lent between lanes.

**What this does not solve.** Legitimate anonymous users still compete with
abusive requests that look the same. If abusive callers qualify as verified,
they can consume the verified lane. Apply separate verified-target controls
if appropriate, and retain independent protections against notification abuse.

**Measured evidence.** In the separate
[release experiment](BENCHMARKS.md#protect-goodput-under-floods), an artificial
trust signal marked 95% of legitimate requests as eligible for the protected
lane. A single shared budget admitted just 0.84% of the offered legitimate
requests, compared with 94.32% using reserved lanes. When 0.5% of abusive
requests were also marked eligible, the separate shared/excess configuration
admitted 51.24% of legitimate work. These are synthetic in-process results with
different lane settings, not measured outcomes of the YAML above. They show
why the quality of the trust signal matters.

Measure successful recovery completions, legitimate denials, classification
errors and notification saturation. Use network/edge protection to stop
unwanted traffic before it reaches the application and a concurrency limiter
to cap simultaneous expensive operations. See
[anonymous goodput](ANONYMOUS_GOODPUT.md).

## Multi-tenant SaaS: enforce overlapping customer and resource limits

**The problem.** An orders API serves many customer organizations, called
*tenants*. Each tenant has many user accounts, and they all share a database.
We want to protect the database from excessive total traffic, each tenant
from a runaway account, and the service from a particularly busy tenant.
Consider just 100 customer organizations with 1,000 accounts each (100,000
accounts). An exact map might be affordable at this size; the reason to use a
composed admission engine is that the database, tenant and account are three
independent constraints. Their relationship does not change with identity count.

**Three budgets, one decision.** Imagine the following limits:

| Who shares the budget? | Rate | Burst |
| --- | ---: | ---: |
| All requests to the orders service | 2,000/s | 400 |
| Each tenant (customer organization) | 100/s | 20 |
| Each authenticated account | 10/s | 5 |

These are independent budgets. Every order request must find one permit in
all three. Creating a single bucket for each tenant/account combination would
let a tenant gain capacity by adding accounts, and would not enforce the
database-wide ceiling. Checking three independent buckets sequentially could
also spend a database permit before discovering that the account is denied;
Ratebraid commits all required charges together, or none.

The application supplies a verified tenant and account identifier; account
identifiers must distinguish users in different tenants (for example, a
tenant-qualified account ID). In the policy, `keyBy: [policy]` makes a single
shared budget, while `keyBy: ['attribute:tenant']` makes a separate budget for
each tenant.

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

**Walk through three requests.** Assume tenant A and account 7 have already
used most of their capacity. The following numbers are permits left at one
instant (with no refill between rows):

| Attempt | Service before | Tenant A before | Account 7 before | Outcome | Balances after |
| --- | ---: | ---: | ---: | --- | --- |
| First | 3 | 2 | 1 | Admit | 2 / 1 / 0 |
| Second | 2 | 1 | 0 | Deny | 2 / 1 / 0 |
| Different account in A (one permit left) | 2 | 1 | 1 | Admit | 1 / 0 / 0 |

The rejected second request leaves the two remaining service permits and one
tenant permit untouched. Another eligible account in tenant A can use them.
This is what atomic admission buys: a request that cannot proceed does not
consume unrelated capacity. Real per-identity budgets may conservatively
deny more requests than these idealized balances (see the search example).

**Integration and limits.** Run the check before every relevant database
operation. Identify tenants and accounts from authentication, not arbitrary
headers. Match the route value your application actually supplies; for example,
Spring MVC may supply `/orders/{id}` instead of `/orders/123`.

The tenant's 100/s is an upper limit, not a guaranteed minimum. Other tenants
can exhaust the shared service budget. For reserved capacity by business tier,
use a partition like the recovery example. If you need durable exact quota shared
across replicas for every tenant or guaranteed fair queueing, use a separate
shared quota or scheduling system.

**Validate.** Test a busy tenant alongside quiet tenants, using many changing
account IDs. Verify that denied requests do not spend unrelated permits.
Track completed orders, database saturation and extra denials relative to an
exact implementation of the same policies (the reference limiter).
See [reference fidelity](BENCHMARKS.md#enforce-budgets-across-traffic-shapes)
and [Spring Boot integration](SPRING_BOOT.md).

## Public search: keep limiter state bounded under churn

**The problem.** A public search API sees many visitors, often from short-lived
sessions. Ratebraid needs to remember recent usage for each client so that the
next request can be allowed or denied correctly. With a conventional exact
bucket per client, retaining state for millions of distinct IDs can consume
substantial memory. Dropping an entry too early can let that client receive
a fresh burst before its old budget has recovered.

**Protect two things.** Limit total search starts to 5,000/s and each client
to 1/s (one immediate start from a full client budget). The total limit
protects the search engine even as new clients arrive; the per-client limit
contains repeated requests.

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

Set `client` to a stable identifier for a server-recognized session or
client. Requests with no ID share one fallback budget.

**How the memory limit works.** Instead of creating an unbounded number of
exact buckets, Ratebraid keeps an exact cache for frequently used keys and
a fixed-size shared structure (a **sketch**) for other keys. The sketch
remembers outstanding usage, even when a key leaves the cache. Since
different identities can map to the same cells, it may deny a request
that a full exact limiter would admit. We call this a conservative denial.
The benefit is a configured state budget whose size does not grow with every
new identity; the cost is possible extra denials. This is predictability in
support of safety and composition, not an exactness or latency guarantee.

The sketch has a configurable number of rows (*depth*) and cells per row
(*width*). A wider sketch uses more memory but reduces the chances of
unrelated clients sharing state. If your experiment allows up to 250 extra
denials per million distinct keys, a setting worth evaluating is:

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

In those trials, the middle width met the illustrative target of no more
than 250 extra denials per million keys. The numbers measure the estimated
size of primitive arrays only, not the total Java heap or actual resident
memory. The separate total-search policy also changes the requests reaching
the client budgets, so the figures are not a prediction for this combined
configuration.

Use a workload with your own session patterns, including returning IDs and
very busy clients; memory, collision rates and processing cost depend on
those patterns. Use exact buckets if extra denials are unacceptable and
exact state can be retained safely.

**Validate.** Compare admissions with a reference limiter that stores exact
state for every client. Measure conservative denials, actual heap and garbage
collection, and the latency of checks. Separately limit the number of
simultaneous searches. See [tuning](TUNING_GUIDE.md#example-1-size-a-high-cardinality-policy).

## Multi-region: protect fixed entitlements without a quota RPC

**The problem.** Three application instances call the same dependency, which
can allow 1,000 starts/s with a burst of 100 across all callers. Two instances
run in Mumbai (`asia-south1`), and one runs in Delhi (`asia-south2`).
If each enforces 1,000/s locally, the three can collectively start 3,000/s.
A central quota store would coordinate this, but introduces a remote operation
and its own failure modes.

**Give each instance a fixed share.** Ratebraid calls a participating instance
a *member*. Rather than sharing one remote counter, give each member a
non-overlapping portion of the total rate and burst. Each member decides
locally whether its own portion can afford the next request.

Declare the total budget first, then supply the same member plan to every
instance. In the example, weights 3:3:4 mean 30%, 30%, and 40% of the total.
Each instance uses its own unique `memberId` when building the gate.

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

The table shows nominal allocations; the implementation rounds down where
necessary. If Mumbai 0 receives much more than 300/s while Delhi receives
only 100/s, Mumbai 0 cannot borrow Delhi's unused share. Delhi retains
its ceiling. This is the trade-off: fixed shares isolate regions and need no
remote quota call, but unused capacity at one member may stay unused.

Every live member must use the same fixed plan and a different identity.
Members start with zero permits by default so that a restart does not grant
a fresh burst. For a per-caller policy, each member enforces its own portion
of that caller's budget; there is no shared record of that caller across
members.

**What happens during failure?** If Mumbai 0 crashes, its 300/s share is
unavailable until it is safely restored or reassigned. Before starting a
replacement with the same member ID, ensure the old instance can no longer
admit work. This is called *fencing*: two live instances must never spend
the same share. The replacement starts empty rather than recreating a burst.
The current source tree also provides a [fenced owner](SOURCE_BUILD.md#one-live-owner-for-a-fixed-share)
with an OS lock and durable generation on one host. This helps prevent local
restart overlap; external orchestration is still required across hosts.

Members can continue enforcing their fixed shares if communication between
regions is interrupted. Do not start a replica with the full budget or change
the plan independently when scaling. Changing the member ceilings safely
requires coordination. As an optional advanced mode, an authenticated
allocator can issue time-limited grants (*leases*) below each member's
fixed ceiling. These grants cannot borrow another member's allocation;
an expired grant denies admission.

**Validate.** Test that admitted work across all members fits the configured
total rate and burst, even when demand moves between regions. Test restarts and
the prevention of duplicate member identities. Measure successful work and
unused quota by region. If you need all regions to share idle capacity
automatically, rapid arbitrary reassignment or a durable exact global counter,
a shared quota service may be preferable. See
[production deployment](PRODUCTION_GUIDE.md#deployment-decision).

## Outbound calls: protect a partner API and contain noisy tenants

**The problem.** A shipping provider allows your service to start 100 requests/s
(burst 20) with its shared credential. Many customers use that credential.
If one customer makes repeated requests, they may use all the provider quota.
Imagine that one incoming order triggers three shipping requests and one
of those has to retry. An inbound rate limiter sees one order; the provider
sees four attempts.

**Limit actual attempts.** Create one budget for all calls using this
credential and another for each tenant (5/s, burst 5). Check both immediately
before each attempted provider call, including attempts from background jobs.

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

The `route` in this example is the application's name for an outbound
operation, not necessarily an inbound HTTP URL. Create a context containing
`/partner/shipping` and the authenticated tenant when making the call.

**Combine with other protections.** A retry mechanism repeats certain failed
calls. A circuit breaker temporarily stops calling an unhealthy provider; a
bulkhead limits the number of calls already in flight. Ratebraid limits how
often calls may start. If you use all three, their order matters:

```text
bounded Retry
    -> Ratebraid admission (credential AND tenant)
        -> CircuitBreaker / Bulkhead
            -> actual provider call
```

The [Resilience4j adapter](RESILIENCE4J.md#correct-decorator-ordering) shows how
to wrap the attempt in this order. Do not immediately retry a Ratebraid denial
or count it as a provider failure. Actual retries for temporary provider errors
must pass through Ratebraid every time.

A breaker or bulkhead may refuse work after Ratebraid has already admitted it.
That attempt can spend a permit without making the provider call. The atomic
decision covers Ratebraid policies, not reservations across other libraries.
Include every process using the credential in its quota; the fixed member
plan in the regional example is one way to split it safely.

**Validate.** Test calls with retries, multiple provider calls per order,
timeouts and HTTP 429 responses. Count actual outbound attempts and successful
work as well as admission decisions. Check how your provider counts usage:
a calendar-window quota, price-weighted request or billing cap is not the
same as a start-rate budget. Use durable shared accounting for those
requirements.

## Protect live work from batch exports

**The problem.** An inventory service handles live user requests and runs
large, scheduled exports. Both use the same storage system. If they share one
rate budget, the exports can consume it and leave live readers waiting or
rejected.

**Reserve capacity for live starts.** Reuse the partition idea from recovery.
Label the two kinds of work `live` and `batch`. The application's own execution
path decides that label (a client must not be able to claim live priority).
Provide the same logical operation `/work/inventory` to Ratebraid from both
the live and background paths, so both share the whole storage budget.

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

Live work gets 450 starts/s (burst 90); batch work gets 50/s (burst 10).
Idle live capacity is not automatically given to batch.

**Starting work is different from running work.** A rate budget limits the
number of starts, not the number of operations still using storage connections.
For example, at a steady 50 exports/s with an average duration of ten seconds,
about 500 exports may be running at once. This is why a separate concurrency
limit is useful: it caps simultaneous operations. Give live work its own
concurrency allowance if you need to protect resources from long exports.

Keep waiting export jobs in a bounded durable queue and defer them when
admission is denied. Do not run the export after a rejected check, and do
not let other worker entry points bypass the same budget.

**Validate.** Run long exports while sending live traffic. Measure completed
live requests, waiting time, simultaneous work and tail latency (for example,
p99, the time within which 99% of requests finish). These are more useful than
the number of starts alone. Use a fair scheduler if waiting jobs need
guaranteed turns, borrowing of unused shares or deadline ordering.
[Local permit escrow](LOCAL_PERMIT_ESCROW.md) is an advanced experimental
option for diagnosed contention between threads inside one JVM, not a job
scheduler or cross-region quota allocator.

## Deployment checklist

- Start with the scarce resource you want to protect. Identify every path
  that starts work against it, including background tasks and retries.
- Decide which requests share a budget, how much work can start per second,
  how many immediate starts are safe, and which groups need separate capacity.
- Supply reliable IDs and class labels from the application. If several
  instances share a quota, give each a unique, non-overlapping share.
- Keep one long-lived gate for each quota owner and check once per start.
  Unmatched requests are allowed; test policy coverage before rollout.
- Protect the network, simultaneously running operations, waiting jobs and
  unhealthy dependencies with the appropriate separate mechanisms.
- Test against a reference implementation of the same policies. Measure
  successful legitimate work, extra denials, CPU, memory and tail latency.
  Roll out gradually and rehearse restarts and failures.

Next: [choose Ratebraid or an alternative](COMPARISON.md), [integrate a
gate](GETTING_STARTED.md), [tune](TUNING_GUIDE.md) and [operate in
production](PRODUCTION_GUIDE.md).
