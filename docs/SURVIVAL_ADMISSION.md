# Keeping admission available during an incident

See [the owner integration guide](INCIDENT_CONTROL.md) for optional sampled reports, a separate open floor, sustained pacing, composed checks and bounded queue age.

**Experimental, opt-in, single owner.** This branch adds a guard above one static burst-one ledger. The released Java API, YAML defaults, storage layout and Spring integration are unchanged. See the [100M experiment](../benchmarks/analysis/frontier/ceiling/SURVIVAL.md) and [analytical ceilings](../benchmarks/analysis/frontier/ceiling/MODEL.md).

## What each layer solves

| Layer | Where it exists | Use it for | Boundary |
| --- | --- | --- | --- |
| Embedded limiter | Main | Apply route, account and source budgets together without allocating every tuple. Bound high-cardinality memory with exact hot keys and conservative cold debt. | Cold collisions can deny legitimate work. Local decisions require correctly divided shares. |
| Quota shares and local escrow | Main | Split a budget and move local credit to busy workers. Integrate through Java, YAML or Spring. | Deployment owns share assignment and lifecycle. |
| [Exact](EXACT_LEDGER.md) and [packed](PACKED_LEDGER.md) ledgers, owner routing | Experiment | Keep independent identities exact within bounded capacity and avoid shared writes on the owner path. | Full or locally congested storage may refuse new keys. Owner dispatch adds delay. |
| ReadyAdmission | Experiment | Spend service credit only when a key succeeds. Give open requests a chance in a waiting set. | Short ready sets and rotating identities can consume headroom before higher-value traffic arrives. |
| [DebtPlan](../core/src/main/java/io/ratebraid/core/DebtPlan.java) and [SurvivalAdmission](../core/src/main/java/io/ratebraid/core/SurvivalAdmission.java) | This change | Pace grants over an incident, gate verified priority on independent evidence and isolate a bounded newcomer share. | Requires stable principals, honest evidence and an independent eligibility signal. No per-human fairness guarantee. |

## Owner integration

Use one guard per disjoint share on the thread that owns its key ledger. Bind both lanes to that same ledger. Route by canonical principal before scheduling. Keep the origin and all timestamps on the same monotonic timebase, with differences below 2^63 ns. Count **every** outstanding key once in the opening cohorts. Supply upper bounds for their remaining lifetimes and for the ledger's actual rounded debit lifetime. A full lifetime for every unknown residual is conservative. An unknown count must be covered by a safe upper bound or admission must wait.

The following factory assumes a million slots, 900,000 outstanding ordinary debts, a 10,000-slot safety margin and no outstanding newcomer debt. The owner supplies the true maximum lifetime D. This example requires D of at least one minute.

```java
import io.ratebraid.core.*;

final class IncidentGuard {
    static SurvivalAdmission create(SurvivalAdmission.Authority authority,
            ReadyAdmission.KeyGate ledger, long origin, long D) {
        long horizon = 60_000_000_000L;
        var ordinary = new SurvivalAdmission.Lane(90, 1_000_000L,
            new DebtPlan(980_000, D, horizon, new DebtPlan.Cohort(900_000, D)));
        var newcomers = new SurvivalAdmission.Lane(10, 1_000_000L,
            new DebtPlan(10_000, D, horizon));
        var policy = new SurvivalAdmission.Policy(1_000_000, 10_000,
            ordinary, newcomers, 85, 32, 1024, 1_000_000_000L, 30_000_000_000L);
        return new SurvivalAdmission(policy, authority, ledger, origin);
    }
}
```

1. Resolve authentication and newcomer eligibility on the server. Bind a non-throwing ledger such as `owned::checkNanos` that returns zero exactly on commit. Callbacks must never reenter, mutate inputs or throw after charging. An exception may leave a committed prefix.
2. Submit `update(new SurvivalAdmission.Audit(sampleTime, vGood, vTotal, oGood, oTotal), now)` when independent labels for offered ordinary traffic are available. Include refused requests in the sampling frame. Require strictly increasing, fresh samples. A stale or invalid submission throws and leaves the prior report subject to its original expiry.
3. For an independently eligible newcomer, `issue(principal, now)` may return an opaque local ticket. A null result permits ordinary competition under the same key. Each successful issuance occupies one hashed slot for the entire TTL. A live collision blocks issuance. Possession expires and cannot cross owners, principals or instances. The slot remains occupied after redemption. Never deserialize a ticket or honor client-supplied status.
4. Submit only requests already waiting via `admit(keys, tickets, decisions, count, now)`. A null vector or entry selects ordinary admission. An invalid presentation is refused. The first valid entry for a principal wins duplicate conflicts in this set. A grant consumes one service credit, one slot and one keyed debit. Only successful newcomer grants spend tickets. Inspect the original positions in decisions and monitor `state(now)`.
5. Keep the guard alive across horizon boundaries. Bypasses, resets and migration without transferring debt break the assumptions. The guard has no cross-host coordination or durable recovery. Upstream queues still need independent bounds and overload controls.

## Accounting and policy

For each lane let C be its capacity, L its conservative live count, P grants since the current horizon began, B the service burst, H the horizon and t elapsed in that horizon. Set R = C − L + P. For R ≤ B unlock R. Otherwise unlock

    U = B + floor(t / ceil(H / (R − B))).

Only max(0, U − P) additional grants may compete for available service. Since t < H, U < R when R > B. Admissions leave R unchanged and confirmed expiry increases R. Integer spacing can leave room unused. A new horizon only resets spending counters. Service refills continuously up to its burst and existing debt stays charged. A quiet interval can allow catch-up. The bound protects inventory, with no guarantee that a particular grant will succeed.

Each lane uses 65 counters with width w = ceil(D/64). Round initial residuals up to a boundary and retire later grants at the 65th subsequent boundary. H ≤ D prevents any same-horizon grant expiring early. The planner never borrows future expiry. Placement failures remain possible at any aggregate utilization. Fixed overhead scales with the ready-set width, credential table and number of owners. Ticket objects and evidence collection have costs outside the packed ledger measurement.

For each class use radius sqrt(log(200)/(2n)). Prefer verified only if its lower estimate strictly exceeds the open upper estimate. Under independent representative Bernoulli samples from stable populations, two one-sided Hoeffding bounds give at most 1% ordering error per preselected snapshot. Repeated testing, biased labels, population changes and selective queue loss can invalidate that interpretation. This is a decision rule, with no built-in adjudicator.

While priority is active, shuffle each class and limit ordinary open grants across sets to floor(U × (100 − reservePercent)/100), less open spending so far. Previous neutral spending counts against that ceiling. When evidence is missing, expired, ambiguous or reversed, draw uniformly among ordinary candidates within each set. An 85% reserve was chosen for one workload. It can strand credits and **does not guarantee a minimum open share**. Ticket holders compete in a separate randomized lane even in neutral mode. Rotation alone cannot expand either lane. A compromised issuer can still fill the entire newcomer allocation.

## What was verified

[Lean](../formal/lean/Survival.lean) checks the inventory, expiry timing, shared allowance, capped batch transitions, service envelope and abstract slot accounting. Ordering is conditional on both intervals covering the truth. [TLA+](../formal/tla/Survival.tla) examines three principals, two lanes, one ticket slot and four clock steps. It checks conservation and detects seven deliberate faults. [Java tests](../core/src/test/java/io/ratebraid/core/SurvivalAdmissionTest.java) exercise the implementation including partial storage allowances, clock wrap, reentry, denied retries and credential misuse. These checks leave Java refinement, production identity quality and availability under arbitrary arrivals open.
