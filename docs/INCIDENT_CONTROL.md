# Operating incident admission

**Experimental Java API.** These additions leave the storage format and released defaults unchanged. Read the [existing guard contract](SURVIVAL_ADMISSION.md) first. The [paired evaluation](../benchmarks/analysis/frontier/deadline/README.md) covers scheduled deadlines, early loss, audit quality and ten simulated days of renewals.

## Choose an inventory policy

A finite incident and sustained load require different plans.

* Use the existing `new DebtPlan(capacity, lifetime, horizon, opening...)` for a known incident horizon with explicit outstanding cohorts. Spending spare capacity over that horizon can strand service for hours afterward.
* Use `DebtPlan.sustained(capacity, lifetime)` for an initially empty, permanently disjoint share of fresh debts. Put continuously renewed incumbent slots in the policy margin. The application has to bound that incumbent population and enforce the same canonical ledger on both paths. Never grant an incumbent reservation to a newly minted identity by assertion. Do not count a debt in both shares.
* Use the **rounded maximum lifetime** of the actual principal ledger. Budget additional physical headroom for placement refusals. Exactly filling every nominal slot is unsafe as an availability assumption.

Let w be ceil(lifetime/64), S = 65w, C the lane capacity and B the lesser of the service burst and C. Steady credit uses spacing d = ceil(S/(C − B + 1)). An admission costs d nanoseconds of credit and the balance clips at Bd. In every half-open interval of S nanoseconds, at most B + floor((S − 1)/d) ≤ C new grants fit. Every retained grant lies within such an interval. The planner also checks live inventory on each grant. It discards unused credit beyond the burst and keeps both credit and existing inventory through horizon boundaries. An idle interval cannot produce more than B immediate grants.

## Decide how much open traffic to protect

The optional open floor limits verified consumption even while verified priority is off. For a floor of f percent and an ordinary burst b, the verified sub-budget starts at floor(b × (100 − f)/100) and refills at that many credits per service period. Verified grants also cannot exceed U − floor(Uf/100) within an inventory epoch with U unlocked. Refused keys incur no spend. This leaves opportunities for **ordinary unaided traffic**, independently of the separate newcomer lane. The floor can strand capacity and offers no individual guarantee against a flood of other open identities. Do not assume it increases total goodput.

The existing verified reserve caps ordinary open spend only during verified priority. Choose a combined percentage at most 100, leaving enough burst granularity to represent both classes. The fixed-floor trials use 85% verified reserve and a 10% open floor. Start with zero. In the paired trials, the 10% floor did not reliably improve timely unaided grants.

## Sample the right population

Attach one [OutcomeAudit](../core/src/main/java/io/ratebraid/core/OutcomeAudit.java) to each guard. Use a separate trusted adjudicator that can evaluate a request even when refused. Never accept a client verdict or infer legitimacy from whether service was allowed. The sink should enqueue a handle without blocking. Join the adjudicator's result to that exact handle and invoke `audit.resolve(sample, legitimate)` on the owner thread. Dropping a handle leaves the sample unresolved. No identity or ticket is portable between instances.

The guard samples one distinct valid entry per principal per ready set with independent probability 1/oneIn. It samples after ticket assignment and before selection. Overflow disables priority for the next window. Calling `guard.closeAudit(now)` seals a window and installs its conservative report. Only a fresh, strictly separated report supports priority. Age runs from the start of observation. Late, foreign and repeated responses are rejected. Manual updates are disabled on a sampled guard. Choose a closing interval shorter than the audit TTL and longer than typical adjudication lag.

Unresolved verified offers count as bad and unresolved open offers count as good in the priority calculation. Ticket outcomes stay separate. `verifiedLeakage()` and `ticketLeakage()` return minimum and maximum fractions consistent with unresolved labels, conditional on some bad offers. Overflow or no possible bad offers yields [0,1]. These are sample bounds. They exclude sampling error, drift, aliases and anything lost upstream. Ticket leakage measures successful ticket presentation among bad nonverified samples, which can be lower than upstream issuer eligibility because of collisions. Measure the original issuer decision separately. Preferential queue loss changes the population again.

## Owner setup

The following example assumes an owner share of 1,050,000 slots. A fixed 1M incumbent reservation leaves 40,000 ordinary and 10,000 newcomer slots. All inputs must use one monotonic clock. Create the mailbox with the actual ingress and owner threads. Each key must always route to the same owner.

```java
import io.ratebraid.core.*;
import java.security.SecureRandom;
import java.util.function.Consumer;

final class IncidentExample {
    static SurvivalAdmission create(SurvivalAdmission.Authority auth,
            ReadyAdmission.KeyGate keyGate, OutcomeAudit audit, long origin, long lifetime) {
        var ordinary = new SurvivalAdmission.Lane(45, 1_000_000,
                DebtPlan.sustained(40_000, lifetime));
        var tickets = new SurvivalAdmission.Lane(5, 1_000_000,
                DebtPlan.sustained(10_000, lifetime));
        var policy = new SurvivalAdmission.Policy(1_050_000, 1_000_000,
                ordinary, tickets, 85, 32, 64, 1_000_000, 5_000_000_000L);
        return new SurvivalAdmission(policy, auth, keyGate, origin,
                new SecureRandom(), 0, audit);
    }

    static OutcomeAudit audit(Consumer<OutcomeAudit.Sample> sendForReview) {
        return new OutcomeAudit(256, 20_000, sendForReview);
    }

    static ReadyAdmission.KeyGate compose(RatebraidLimiter limiter,
            RatebraidLimiter.Budget principal, RatebraidLimiter.Budget route, long routeKey) {
        return new ComposedKeyGate(limiter, principal,
                new ComposedKeyGate.Requirement(route, ignored -> routeKey));
    }
}
```

Use either `owned::checkNanos` with one owned ledger or the illustrated [ComposedKeyGate](../core/src/main/java/io/ratebraid/core/ComposedKeyGate.java) with one existing limiter and its static burst-one principal budget. The latter atomically checks all mandatory targets in one reusable batch. Key mappings must be deterministic, non-reentrant and side-effect free. A route denial leaves the principal, ticket, service and inventory untouched. Other targets have their own storage and lifetime policies. Do not chain two independent committing ledgers.

## Control queue residence

Create `new OwnerMailbox(ingress, owner, capacity, maxAgeNanos)` with a power-of-two capacity per pair. Ingress calls `offer(requestId, canonicalKey, now)` once and handles a false return as an immediate full-queue refusal. The owner constructs `new MailboxAdmission(mailbox, guard, width, serverCandidatePredicate)`. Call `drain(now)` on available work, then consume every `requestId(i)` and `decision(i)` before the next drain. Only `ReadyAdmission.GRANTED` permits downstream work. The candidate predicate only requests issuance. The trusted authority still decides eligibility.

A batch copies a bounded prefix and releases queue slots before the ledger check. There is no wait to fill a batch. Expired items get `MailboxAdmission.EXPIRED` before sampling or ticket issuance. Age is checked at the start of a drain. CPU stalls and ledger work can still push a decision beyond that age. The queue owns no workers, timers, retries or network responses. For the lower-level batch API the caller must suppress expired work. Respect the single producer and single consumer contract, consume results on the owner, and handle failures without replaying a potentially committed prefix.

Measure full and expired counts by traffic class, scheduled and local latency for successful grants, observed queue age, unresolved sample fractions, placement refusals and per-hour renewal losses. A lower decision p99 alone is insufficient to enable expiry.

### Issue and admit in one call

When the owner discards credentials after one presentation, it can use
`MailboxAdmission.synchronous(mailbox, guard, width, serverCandidatePredicate)`.
The predicate runs inside the guard, immediately before each attempted issue. It must be nonblocking and must not call back into the guard. The existing constructor remains available.

For an owner that already has a ready set, reuse the same buffers across calls.

```java
// Allocate once per owner. Populate principals and candidate flags for each batch.
boolean[] requested = new boolean[width];
byte[] result = new byte[width];
// Before each call set every flag below count from trusted server state.
for (int i = 0; i < count; i++) {
    requested[i] = serverCandidatePredicate.test(principals[i]);
}
int grants = guard.admitFresh(principals, requested, result, count, now);
```

On normal return each flag reports successful issuance. Only a `GRANTED` result permits service. A collision or failed eligibility check leaves the request on the ordinary path. Issuance precedes deduplication. Even a duplicate or refused request holds its issued slot through expiry. An issued credential cannot be saved or retried here. For delayed presentation or retries, retain the existing `issue` and `admit` flow.

The first synchronous call adds a timestamp per ticket slot and a key and flag per batch position. Later calls reuse the buffers. Both paths share one slot table and the same debt, audit and key checks. Keep input buffers unchanged throughout each call. If a dependency throws, some slot reservations and grants can already be committed. Do not replay the batch or consume the flags as output on failure.

## Carry an absolute deadline

Use the four-argument mailbox constructor for plain age checks. Use the five-argument constructor with `new OwnerMailbox.Limits(forecast, predictivePercent)` to opt in to feedback. Both settings default to off. Keep one bound guard for the entire life of a controlled mailbox. Use `submit(id, key, arrival, now)` with trusted monotonic timestamps on the same timebase as the owner. A scheduled load test supplies scheduled arrival. A gateway supplies the earliest trusted ingress timestamp, including upstream wait when available. Never trust a client-supplied clock. Use differences below half the signed clock range and reject future arrivals. Only `QUEUED` transfers responsibility. Return a refusal exactly once for each other disposition.

* `EXPIRED` means the selector already missed the exclusive deadline. `FULL` means there was no room.
* `NO_CREDIT` means neither lane can pay before the deadline under static ownership. Each lane needs both inventory and service. The owner advertises the earlier of the two lane times, capped at one second. The test can miss opportunities to shed. Never transfer credit, change routing, reuse a mailbox after a reset or advance a guard from a second clock.
* `PRESSURE` uses measured batch work divided by entries. Cost rises immediately and decays by one eighth of the gap, rounded up. When the refusal budget permits it, ingress limits backlog to at least one and at most the remaining time divided by that cost, rounded down and capped at physical capacity. This heuristic can reject useful work. The cumulative budget bounds these refusals per mailbox across all classes. It gives no per-class or sliding-window protection.

The convenience dispatcher binds and feeds back automatically. Low-level callers bind the guard on the owner, then call `completed(decisionTime, workNanos, count)` after each nonempty batch with the timestamp used for admission. Before draining, the owner may call `purgeExpired(rejectedIds, now)` and return expiry for every copied ID. Size the scratch to capacity. Expiry is eager only while the owner runs. Use nondecreasing arrival timestamps for full prefix reclamation and always check individual ages on drain. No background process clears a stalled owner.

Count a grant finalized after the deadline separately. It still spends quota. Never infer that an expired response permits a retry or refund. Record scheduled offers, selector lag, accepted handoffs, all dispositions and grants within deadline by class. The [paired experiment](../benchmarks/analysis/frontier/deadline/README.md) shows how to measure them.

## Protect renewals and adapt an optional floor

For a separately budgeted incumbent population, route ordinary renewals to `owned.checkNanos`. For grace alone, use `owned.freshGateForRenewalDelay(maximumDelayNanos)` with an inclusive delay, including zero for ties. It withholds no rows and rejects negative delays and Long.MAX_VALUE. For explicit reserve control, use `owned.freshGate(graceNanos, heldRows)` as the fresh guard's key gate on the **same** FIXED, WORDS or BLOCKED ledger. Choose 0–16 held overflow rows per 512 home groups. Start experiments with zero held rows. A fresh writer may reuse the row when its age since expiry **equals** the grace period. To cover a bounded delay, grace must strictly exceed the delay on the ledger clock. Matching entries are still checked. The one-argument overload reserves all 16. An unrelated fresh miss can conservatively fail on a recently expired victim even if another slot is usable. Grace protects a retained row from these writers only. Unrestricted writers, simultaneous clock rebasing that removes expired rows, and delayed renewals beyond grace can still break continuity. Keep incumbent authentication, service budgets and inventory margins independent of the key check. This API alone supplies none of them.

For a measured floor use `SurvivalAdmission.adaptive(policy, authority, keyGate, origin, random, maximum, audit)`. Use unpredictable draws for a live service. The floor begins at zero. A current report computes the positive gap between the lower open-good fraction and upper verified-good fraction. Treat unresolved open samples as bad and unresolved verified samples as good, then widen each side by sqrt(log(200)/(2n)) for its own sample size n. Multiply by the configured maximum percentage and round down. Overflow, empty pools and stale evidence disable the floor. A capacity change clips existing verified credit. It never tops it up. The rule is a heuristic conditional on the sampled population and cannot guarantee performance under drift or correlated labels. Keep the zero-floor constructor when there is no evidence for a floor.
