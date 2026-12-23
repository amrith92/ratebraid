# Advanced admission modes

The 1.1.0 library includes the opt-in modes below. The
[release notes](RELEASE_1_1.md) explain the changes since 1.0.0 and link to
publication status. Most users should start with the ordinary builder and
explicit independent policies. Enable a specialized mode only when it
solves a measured need. The reference gateway is built from source.

## Choose a storage mode

A budget is a rate and burst; a ledger remembers outstanding usage (debt).
Storage is separate from the policy: a full memory pool must never erase
live debt. Bounded storage can decline an otherwise eligible request.

| Need | Mode | Boundary |
| --- | --- | --- |
| General policies, including larger bursts | Ordinary builder | Default bounded hot-exact and conservative sketch state. |
| Monotonic integer permit credit | `withConservationLedger()` | Conservative rounding; no promise of exact identity for every key. |
| Many policies with peaks at different times | Core `withSegmentedExactMemory(sharedSlots, reservePerPolicy, pageSlots)` | Private reserves plus shared exact pages; static fixed-point only, not leases or escrow. Shared memory is not shared quota. |
| Compositions with contended pinned roots | Core `withStagedAdmission(workers, cpuMillis)` | Keyed preparation, root check, recheck at joined timestamp, then publication under locks. Static allocation; no lease/escrow. |
| Bursts of exactly one permit, high cardinality | [Compacting tag index](COMPACTING_TAG_INDEX.md) with shared exact placement | Explicit opt-in; private and shared exact storage first, then compact tags and conservative fallback. |
| Need to retain exact identity in compact cells | [Quotient binding](QUOTIENT_STORAGE.md) | Static full-start, burst-one, bounded placement; refusals possible on saturation; stricter timestamp constraints for grid mode. |
| Repeated collision refusals | [Retry-aware and optimized reserves](COMPACTING_TAG_INDEX.md#retry-aware-exact-reserve) | Explicit alternative to shared placement; hints change future placement, not eligibility. |

The segmented and compacting builders are low-level core APIs. They are not
transparent switches for every Spring Boot or YAML configuration. For
parameters, maintenance, and staged replay, see
[shared pool design](https://github.com/amrith92/ratebraid/blob/main/benchmarks/SHARED-POOL.md),
[indexed expiry checks](https://github.com/amrith92/ratebraid/blob/main/formal/pool/INDEXED-CERTIFICATION.md)
and [storage measurements](BENCHMARKS.md#shared-exact-placement).

Do not replace a running ledger with empty/full state merely to switch
backends. Preserve outstanding debts or wait for recovery under exclusive
ownership. Do not run both as independent sources of permits.

## More precise accounting

The normal gate checks each independent budget before starting work. In the
optional fixed-point ledger, one permit equals a billion integer nano-permits.
Refill adds credit at a conservatively rounded rate; admission spends it.
The accounting floors the rate and preserves committed debt on cache eviction.
Sketch collisions can still cause conservative denials.

```java
var gate = Ratebraid.builder()
        .withConfig(Path.of("limits.yaml"))
        .withConservationLedger()
        .build();
```

Use this by itself to keep every physical budget. Empty starts and lease
generation changes discard credit conservatively. Very small fractional rates
can round to zero; fractional keyed ledgers may use extra residue storage.
See [fixed-point accounting](CONSERVATION_REFINEMENT.md#fixed-point-admission).

## Remove a redundant aggregate

Consider an 80/s route limit with burst 16, and two separate traffic lanes:

| Logical budget | Permits/s | Burst |
| --- | ---: | ---: |
| Route total | 80 | 16 |
| Verified lane | 60 | 12 |
| Anonymous lane | 20 | 4 |
| Each account | 5 | 2 |

If every request uses one lane (including the fallback), and these are the
route's only consumers, the lanes together cannot exceed 80/s and burst 16.
It is unnecessary to charge the parent again. The independent account budget
still matters. Enable the compiler optimization for eligible, identical YAML
match predicates as shown in the [complete policy example](POLICY_REFERENCE.md#compiling-redundant-aggregate-budgets):

```java
var gate = Ratebraid.builder()
        .withConfig(Path.of("limits.yaml"))
        .withBudgetElimination()
        .build();
System.out.println(gate.eliminatedPolicyIds());
```

This option includes the fixed-point ledger. If the compiler cannot establish
coverage and both rate and burst inequalities, the parent remains a physical
budget; leased grants and escrow plans also retain their budgets. The logical
policy is still present for diagnostics, so do not manually spend an omitted
ID or replay diagnostic bindings. Use the compiled gate/check API. Admission
preserves the parent envelope, not necessarily identical decisions to the old
rounded ledger for every trace.

## One live owner for a fixed share

A static quota plan gives each member a portion of a shared rate and burst.
A rolling restart must not let both the old process and its replacement use
the same portion. `ConservedOwner` provides a local ownership fence: an OS lock
while active and a durable generation record that rejects stale activations.
It enables fixed-point accounting and eligible budget elimination, starts empty,
and exposes no raw limiter, session or batch that could bypass the fence.

For example, two uniquely assigned members share the same policies, with weights
60:40. Run on a trusted local Linux filesystem. Provision an existing private
state directory for the member and persist the generation counter outside the
process. Supply a strictly increasing nonnegative generation on each activation.

```java
import io.ratebraid.api.ConservedOwner;
import io.ratebraid.core.adaptive.StaticQuotaPlan;
import io.ratebraid.core.policy.PolicyCompiler;
import java.nio.file.Path;
import java.util.Map;

var policies = PolicyCompiler.fromYaml(Path.of("limits.yaml"));
var plan = StaticQuotaPlan.weighted(Map.of(
        "asia-south1-node-0", 60L, "asia-south2-node-0", 40L));

try (var owner = ConservedOwner.open(
        Path.of("/var/lib/my-service/admission"),
        "asia-south1-node-0", generation, plan, policies)) {
    // Keep this owner for the lifetime of the service, not one per request.
    long retryNanos = owner.checkNanos(context);
    if (retryNanos == 0) {
        // Start the work exactly once.
    } else if (retryNanos == Long.MAX_VALUE) {
        // No actionable retry (e.g. unavailable owner); fail closed.
    } else {
        // Quota denied; retry delay is advisory.
    }
}
```

Here `generation` is the operator's monotonic generation and `context` is a
trusted `Ratebraid.RequestContext` as in [getting started](GETTING_STARTED.md).
The policy set must be nonempty, with each compiled policy's burst at least one permit. A zero allocated burst or disabled rate can still
deny. Member IDs use lowercase letters/digits, underscores or hyphens, starting
with a letter or digit (maximum 64 characters).

| Lifecycle event | Behavior |
| --- | --- |
| First open | Record generation durably; start with empty budgets. |
| Overlapping open on the same host/directory/member | Reject while the first owner holds the lock. |
| Close and reopen | Close waits for admission decisions to finish. Strictly higher generation required, budgets start empty. |
| Missing/corrupt generation after prior activation | Corrupt records fail closed. A deleted record cannot be distinguished from a fresh member; do not recreate, restore or reset the epoch. |
| Optional fixed-share lease expires | Deny with `Long.MAX_VALUE`; expiry during check may burn committed credit. Close before reopening. |

`ConservedOwner.leased(directory, member, generation, plan, policies, issuedNanos, ttl)`
uses a trusted local monotonic issuance observation and remaining TTL of at
most five minutes. It expires the entire fixed share and cannot renew in place.
The ordinary builder's `withLeasedQuotaShare` instead supports changing a
grant within its configured hard ceiling; do not confuse these modes.

**Operational boundary.** Keep the same member, weights, policies and private
directory across restarts. Use one trusted class loader and a filesystem with
durable directory sync and OS file locking. Exclude hard links, replacement of
epoch files, shared network mounts and descriptors outside the owner. If a
record is corrupt, recover the last trusted generation under external
exclusion, not by deleting or rolling back the file. The guard does not persist
unused permits, drain already admitted downstream work, authenticate grants
or fence a replacement on another host. External orchestration must prevent
overlapping entitlements across hosts and fence old owners before repartitioning.

See the [runnable gateway](REFERENCE_GATEWAY.md) for a lifecycle and HTTP example.

## Experimental worker escrow

When an aggregate is contended, reserving some permits for each worker can
avoid touching one shared balance on every request. Worker-local transfers
remain inside the same JVM and cannot expand its member quota. The default
path stays unchanged; the original `withLocalEscrow(workers, 16, true)`
is the adaptive-16 baseline. Optional variants on both builders:

| Opt-in | Mechanism |
| --- | --- |
| `withConservationEscrow(workers)` | Count-triggered ownership with a one-permit reserve; implies fixed-point ledger. |
| `withCoalescedEscrow(workers)` | Coalesced sibling transfers using the adaptive-16 controller. |
| `withGatedEscrow(workers)` | One writer gate instead of all worker mutexes during global reclaim. |
| `withIncrementalEscrow(workers)` | One slow coordinator, selecting a borrower and one peer at a time. |

Choose one controller. Small bursts retain the shared scalar path by default.
Worker sessions must be exclusive. Fewer simultaneous locks are not a
wall-clock or goodput guarantee: a selected peer may be busy and reclaim can
still traverse the pool; grant transitions and consistent snapshots still
fence it. Read [synchronization measurements](SYNCHRONIZATION.md) and
[conservation evidence](CONSERVATION_REFINEMENT.md), separately from the
historical [1.0.0 experiments](BENCHMARKS.md).

## Verified scope

At the integrated revision, [Java 17/21 build and tests](https://github.com/amrith92/ratebraid/actions/runs/50745909882)
and [formal verification](https://github.com/amrith92/ratebraid/actions/runs/50745909930) passed.
The Lean proofs and finite TLA+ models establish mathematical and abstract
safety properties; the linkage to Java is exercised by tests, not a complete
machine-checked proof of the JVM. Benchmarks are workload-specific, not an
application SLA. See [formal verification](FORMAL_VERIFICATION.md) and
[measured evidence](BENCHMARKS.md#source-build-evidence).
