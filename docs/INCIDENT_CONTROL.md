# Operating incident admission

**Experimental Java API.** These additions leave the storage format and released defaults unchanged. Read the [existing guard contract](SURVIVAL_ADMISSION.md) first. The [evaluation](../benchmarks/analysis/frontier/ceiling/incident/README.md) includes admission loss, successful-request latency, missing evidence and three simulated days of renewals.

## Choose an inventory policy

A finite incident and sustained load require different plans.

* Use the existing `new DebtPlan(capacity, lifetime, horizon, opening...)` for a known incident horizon with explicit outstanding cohorts. Spending spare capacity over that horizon can strand service for hours afterward.
* Use `DebtPlan.sustained(capacity, lifetime)` for an initially empty, permanently disjoint share of fresh debts. Put continuously renewed incumbent slots in the policy margin. The application has to bound that incumbent population and enforce the same canonical ledger on both paths. Never grant an incumbent reservation to a newly minted identity by assertion. Do not count a debt in both shares.
* Use the **rounded maximum lifetime** of the actual principal ledger. Budget additional physical headroom for placement refusals. Exactly filling every nominal slot is unsafe as an availability assumption.

Let w be ceil(lifetime/64), S = 65w, C the lane capacity and B the lesser of the service burst and C. Steady credit uses spacing d = ceil(S/(C − B + 1)). An admission costs d nanoseconds of credit and the balance clips at Bd. In every half-open interval of S nanoseconds, at most B + floor((S − 1)/d) ≤ C new grants fit. Every retained grant lies within such an interval. The planner also checks live inventory on each grant. It discards unused credit beyond the burst and keeps both credit and existing inventory through horizon boundaries. An idle interval cannot produce more than B immediate grants.

## Decide how much open traffic to protect

The optional open floor limits verified consumption even while verified priority is off. For a floor of f percent and an ordinary burst b, the verified sub-budget starts at floor(b × (100 − f)/100) and refills at that many credits per service period. Verified grants also cannot exceed U − floor(Uf/100) within an inventory epoch with U unlocked. Refused keys incur no spend. This leaves opportunities for **ordinary unaided traffic**, independently of the separate newcomer lane. The floor can strand capacity and offers no individual guarantee against a flood of other open identities. Do not assume it increases total goodput.

The existing verified reserve caps ordinary open spend only during verified priority. Choose a combined percentage at most 100, leaving enough burst granularity to represent both classes. The experiments use 85% verified reserve and 10% open floor. These are workload parameters. The existing constructors retain a zero floor.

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
                new SecureRandom(), 10, audit);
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
