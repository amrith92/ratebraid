# Ratebraid concepts

Imagine a checkout service that can safely begin 500 requests per second.
It also needs to limit each account and source independently. An individual
account running out of capacity should not waste capacity that other accounts
could use.

Ratebraid is a composable admission-control engine. It answers **whether a
request may start work now** inside your Java service, before a database call,
another API or other costly work.

Four principles guide the design:

- **Safety:** do not create more permitted work than the configured capacity
  allows; if a budget rejects a request, do not spend permits from any of its
  applicable budgets.
- **Composition:** evaluate every applicable constraint as one decision,
  rather than selecting only one limit or combining identity dimensions.
- **Predictability:** account for admission state and work even when identities,
  contention and arrival patterns change.
- **Isolation:** reserve separate capacity for different owners or traffic
  classes without consulting a distributed quota service for every decision.

The same reasoning applies to a small partner integration with ten tenants
or a checkout service with 100,000 accounts. High-cardinality traffic tests
predictability especially hard, but is not required for composition or safety
to matter.

Admission here concerns the rate at which work starts. Ratebraid does not
identify attackers, schedule requests or limit how many requests are already
running. Combine other controls where those are needed.

## Rate, burst and admission

Think of a budget as a bucket containing permits. Starting one request costs one
permit. The bucket fills gradually up to a maximum balance.

| Setting | Example | Meaning |
| --- | ---: | --- |
| Rate | 100 permits/s | Earn about one new permit every 10 ms. |
| Burst | 20 permits | At most 20 permits can accumulate when idle. |

If the bucket is full, 20 requests can start immediately. While the bucket is
empty, Ratebraid denies additional requests; callers may retry later after
permits replenish. This mechanism is called a token bucket. It limits the rate
of starts; it does not promise how quickly or successfully the work completes.

**Safety:** at a fixed 100/s rate and burst 20, the budget can fund at most
220 admitted starts over a two-second interval (20 saved permits plus 200
new permits). An admission spends credit, refill earns it, and unused credit
may be discarded but not duplicated. This is the basis of the
[capacity envelope and conservation model](FORMAL_VERIFICATION.md#the-kernel).
The bound assumes valid ownership and time accounting.

Ratebraid's `checkNanos` returns zero when it admits a request and spends its
permits. If it returns a positive value, the request is denied; that value is
an estimate of how long to wait before attempting the check again, not a
reservation. For fixed multi-member plans (described below), budgets start
empty by default so a process restart cannot grant a fresh burst.

## Independent budgets, one decision

Return to the checkout service. We might choose three limits:

| Budget | Who shares it? | Rate/s | Burst |
| --- | --- | ---: | ---: |
| Service | All checkout requests | 500 | 100 |
| Account | Each signed-in account separately | 5 | 10 |
| Source | Each caller IP separately | 25 | 50 |

The same request belongs to all three budgets. If its account has run out of
permits, it must be denied even if the service and source still have permits.
Those other permits should remain available for another request. Ratebraid
checks all the applicable budgets and charges all of them only if every budget
allows the request; this is **atomic admission**.

A *policy* describes when a budget applies and whose usage it tracks. Consider
the checkout route:

- `match: {route: '/checkout'}` selects the requests the policy applies to.
- `keyBy: [policy]` defines one budget shared by every matching request.
- `keyBy: ['attribute:account']` defines a separate budget for every account
  ID supplied by your application. An attribute is a named value attached to
  the request context.
- `keyBy: [ip]` defines a separate budget for each source IP.

These are three independent policies, not a single bucket for each possible
account/IP combination. The latter could give an account a fresh budget
whenever the IP changes. The [getting started guide](GETTING_STARTED.md)
shows the full policy and Java code.

The application must supply reliable identities. Derive the account from the
authenticated session, not a claimed account ID in a header; resolve addresses
through trusted proxies. Ratebraid enforces the budgets selected by those
inputs, but does not authenticate the inputs itself. See
[policy configuration](POLICY_REFERENCE.md).

## Bounded state for many identities

To enforce a per-account budget, a limiter must remember how much each account
has recently spent, or its outstanding usage (often called *debt*). A busy
account should not receive a fresh burst just because the limiter stops
remembering it. A conventional exact map grows with the number of identities
it retains.

Ratebraid bounds the size of that memory instead. It keeps exact entries for
frequently used identities (the **hot cache**) and a shared table of recent
usage for other identities (the **sketch**). When an identity leaves the cache,
its outstanding usage is still represented in the sketch. A cached entry can
inherit conservative debt when first promoted from the sketch.

Different identities can map to the same cells. Such a collision can make the
limiter more restrictive and deny a request an exact, unbounded implementation
would allow; this is a **conservative denial**. Collisions must not create
additional permits. A wider sketch uses more memory to reduce collisions; a
larger hot cache keeps more identities exact while resident.

Predictability means choosing how much state a policy can occupy before
traffic arrives, rather than relying on a small observed identity set forever.
It does not mean an exact result for every key, constant wall-clock latency
or no contention. Rebase work and the number of applicable budgets also matter.

A shared service-wide budget can follow a separate exact path rather than
being approximate. The [cardinality experiment](BENCHMARKS.md#bounded-high-cardinality-state)
shows measured memory and conservative denials over a million distinct keys.

## Three levels of isolation

The next three patterns are useful when one activity should not take all
another activity's capacity.

**1. Different budgets for the same request.** The checkout example protects
the entire service while also controlling each account and source. An account
limit is a maximum, not a promise that the account will always receive that
rate if the service-wide capacity is exhausted.

**2. Fixed shares across servers.** Suppose three Java processes (called
*members*) in Google Cloud regions `asia-south1` and `asia-south2` share one
1,000/s quota. Give them 50%, 30% and 20%. Each runs its own gate and enforces
500/s, 300/s or 200/s respectively. No remote call is needed to check a
request, and a busy server cannot spend a quiet server's reserved permits.
This is called static quota allocation. All live members must have unique
identities and use the same plan. An old member must be stopped from admitting
work before a replacement can take its share (called *fencing*). Idle capacity
can be stranded; static mode does not borrow or transfer it automatically.
An optional authenticated external allocator can issue time-limited grants
(*leases*) below each member's fixed ceiling.

A different option for two synchronized, equal owners is
[one-burst lending](REFILL_ENTITLEMENT.md). If a gateway uses 20 of its 50
starts, it can lend 30 after processing its own queue. Both gateways get
their original 50 at the next full refill, even if the borrower is still
busy. This experimental source-only controller requires a shared refill
boundary. Static plans keep their existing behavior.

**3. Separate capacity for traffic groups.** Imagine a password-reset
service that recognizes requests from a securely validated existing device or
session, and labels the others anonymous. The application, not the limiter,
makes that classification. Reserve some of the route's rate/burst for each
group. Ratebraid calls this a partition, or separate **traffic lanes**. A flood
in the anonymous lane cannot directly spend the verified lane's permits;
legitimate anonymous requests still compete with abusive requests that look
the same. Incorrectly trusting abusive requests can also exhaust the protected
lane. The [goodput experiments](BENCHMARKS.md#protect-goodput-under-floods)
measure this trade-off.

These approaches can be combined. For example, split a regional allocation into
live and background-work lanes, then apply per-account limits to eligible
requests. Each class remains bounded by its member's fixed share. Other
budgets shared between classes can still affect isolation. The
[use cases](USE_CASES.md) show complete configurations.

## Contention within a JVM

A single service-wide budget can become busy when many application threads
try to spend permits simultaneously. The ordinary admission path is the
default.

An optional experimental mechanism, **local permit escrow**, divides that
same budget among workers within one Java process so they can use reserved
permits locally. A worker can reclaim idle permits or adapt ownership of
future refill according to admitted work. It never increases the total
number of available permits. Per-key state stays shared, and admission
still checks all applicable budgets together.

Escrow is useful only when profiling demonstrates contention at an aggregate
budget. Small bursts default to the shared scalar path.
See [escrow design](LOCAL_PERMIT_ESCROW.md) and its
[measured trade-offs](BENCHMARKS.md#reduce-local-contention-without-stranding-capacity).

## Optional admission modes in 1.1.0

These opt-in changes preserve the underlying admission contract.

- **Conserve permit credit with integers.** A budget earns permits as time
  passes, spends them on admitted work, and may discard unused credit; it must
  never create extra credit. The fixed-point ledger represents fractions as
  integer nano-permits (one billionth of a permit), with conservative rounding.
- **Avoid unnecessary checks.** Suppose a route allows 100/s and burst 20,
  and its only two traffic lanes allow 80/s with burst 16 and 20/s with burst 4.
  Every request uses one lane, so those lanes already bound the total route.
  The compiler can omit the extra route debit if it proves that relationship.
  Independent account and source limits still apply.
- **Protect a member across restarts.** Give a member a persistent private
  directory. A lock prevents two owners on that host from admitting at once;
  a recorded generation rejects stale restarts. A replacement starts empty.
  Deployments across hosts still need an external exclusion mechanism.

- **Keep more exact debt within a fixed memory budget.** A policy can borrow
  unused exact storage pages without borrowing another policy's permits.
  When a static burst-one ledger runs out of exact storage, compact tags
  retain conservative debt; collisions may refuse eligible requests.
  Shared exact placement is recommended before trying retry reserves.
- **Reclaim surplus refill.** A two-class partition may optionally use unused
  refill that would otherwise be discarded to retire sibling debt. The class
  rates then represent reserves, not strict individual ceilings.

See the [advanced admission guide](SOURCE_BUILD.md), [policy reference](POLICY_REFERENCE.md#reclaim-unused-refill)
and [Admission Bench](https://github.com/amrith92/admission-bench) for
reproducible comparisons.

## Read the evidence correctly

Safety and composition are requirements of the admission decision. Predictability
and isolation need evaluation under the deployment's normal and adverse traffic.
Keep the following measurements distinct:

- **Safety:** whether each admission fits every applicable exact budget.
- **Composition:** whether a denied multi-budget decision leaves admission
  credit untouched and an admitted one charges every selected budget.
- **Reference fidelity:** matching approvals compared with an exact reference
  using the same policies and timestamps. Report missed and other legal approvals
  individually, not merely the difference of total grants. High fidelity
  does not imply high legitimate goodput.
- **Legitimate goodput:** admitted legitimate requests divided by all offered
  legitimate requests. An admitted request may still fail downstream, so
  measure actual successful service work separately.
- **Predictability:** configured state versus actual heap, allocation per
  operation, latency distribution and synchronization work under churn, contention
  and saturation. JMH measures operation latency in the release experiments.
  These do not include network time, application work or queueing.

A mathematical proof of the capacity law is not a proof of all JVM behavior.
See [formal verification](FORMAL_VERIFICATION.md) and [measured evidence](BENCHMARKS.md).

Continue with [getting started](GETTING_STARTED.md), [use cases](USE_CASES.md),
[comparison](COMPARISON.md), [tuning](TUNING_GUIDE.md) and
[production deployment](PRODUCTION_GUIDE.md). For implementation details see
[algorithmic guarantees](ALGORITHMIC_DESIGN.md).
