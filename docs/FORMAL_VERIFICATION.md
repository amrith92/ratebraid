# Conservation laws and formal verification

Ratebraid's admission engine is intended to enforce capacity by conserving
permit credit, rather than predicting traffic. This research track introduces
a formal specification independent of Java performance heuristics.

**Scope:** exact integer-credit models, pure snapshot transactions, static
quota ownership, and a bounded abstract interleaving model. This is not yet a
proof of JVM arithmetic, Java memory-model behavior, delivery of leases,
production goodput or latency. Stable runtime behavior is unchanged.

## The kernel

Use a positive unit of credit per admitted request, integer capacity C and
nonnegative elapsed refill allowance. At any instant the model contains
credit c, cumulative spend S, and cumulative allowance E.

A refill advances E by e and sets c to min(C, c+e); spending u requires c≥u
and subtracts u from c while adding it to S. Expiry or restart may discard
credit but cannot erase historical spend or mint credit.

For every valid transition:

```
S' + c' + E <= S + c + E'
```

Induction over a finite trace yields, for arbitrary endpoints s,t with
c(s)≤C:

```
S(t) - S(s) <= C + E(t) - E(s)
```

The starting point can be any reachable state, not only initialization.
With constant rate R and elapsed interval dt, require
E(t)-E(s)≤R*dt in the chosen units. Rate/clock arithmetic is a separate
refinement obligation. Refill may be conservative. No assumption about
arrival distribution appears in the conservation theorem.

## Lean model obligations

Lean sources: [RatebraidFormal.lean](https://github.com/amrith92/ratebraid/blob/main/formal/lean/RatebraidFormal.lean)
(the branch containing this page has the proposed sources; the main link
will resolve after merge).

| Law | Lean statement | Scope |
| --- | --- | --- |
| Local interval envelope | `intervalDifference`, `constantRateEnvelope` | Unbounded trace length, exact nonnegative integers |
| Admission composition | `compositionCommit`, `compositionReject`, `compositionUntouched` | Pure snapshot transaction, arbitrary index type |
| Conservative sketch debt | `rowMinimumLowerBound`, `mirrorPreservesOwnDebt`, `collisionCannotReduceDebt`, `debtRebaseMonotone`, `conservativeDecision` | Max-mirroring/min-recovery and conservative rebase, conditional on the debt relation |
| Static quotas | `sumDominance`, `partitionEnvelope`, `twoWayFloor` | Sum of local bounds, conservative floor arithmetic |
| Redundant parent | `cappedRefillDominates`, `parentCanAdmitLeft`, `parentCanAdmitRight` | Two exact disjoint child balances; induction/repetition gives the partition argument |
| Worker escrow | `transferConservation`, `transferFits`, `capShrinkConservation`, `sufficientHeadroom` | No minting during individual transfers or cap shrink |
| Structural allocator | `proportionalAllocation`, `proportionalDeficit` | Conservation and stationary fluid mismatch bound in common integer numerator units; not a convergence/throughput theorem |

The model counts spend in credit units. Mapping these to Java's unit-permit
request counts requires a positive fixed unit and exact arithmetic or a
conservative numerical representation.

### Redundant parent

Suppose two child buckets are the only consumers of their parent; every
successful request spends exactly one child. Parent balance p dominates
child balances a+b initially, parent cap dominates their summed caps,
and parent refill dominates their summed refills over each common interval.
The capped refill theorem preserves p≥a+b. If either child can pay, then
the parent can pay; subtracting the same cost from both systems preserves
the relation. By induction, the root cannot deny an otherwise-admissible
child request. This supports a future compiler optimization.

Do not apply this optimization to overlapping selectors, unrelated parent
consumers, independently initialized empty/full ledgers, varying clocks,
approximate parent state, or inadequately specified lease transitions.
No runtime optimization is included in this change.

### Regional isolation and local escrow

Static ceilings must be immutable and non-overlapping. Summing local
envelopes gives an aggregate envelope whenever local caps and elapsed
allowances sum to no more than the global values. Offered traffic is not an
input to these bounds. Arbitrary local worker repartition is allowed when
it conserves the local cap, rate and existing credits; no worker transfer
crosses a region boundary. A generation transition discards old credit
and does not refill across the transition. Authenticity and a durable
generation fence are external assumptions, not implemented by this model.

### Parameter-reduced worker allocation

For n workers, burst B≥n, and nonnegative committed sample counts c_i with
M = sum_i c_i > 0, try cap fractions proportional to the common-denominator
numerators

```
q_i = M + (B-n)*c_i
sum_i q_i = B*M
```

Assign q_i/M permits of burst and q_i/(B*M) of refill entitlement. The
whole-permit reserve per worker is one, independent of the observed skew.
The ideal share is c_i/M, with numerator B*c_i. Its positive shortfall is
max(0, B*c_i-q_i) = max(0, n*c_i-M) ≤ (n-1)*c_i. Thus summed shortfall
divided by B*M is at most (n-1)/B, since the distribution sums to one.
`proportionalAllocation` and `proportionalDeficit` establish the integer
identities/inequalities for arbitrary list length, not just two workers.
This is a bound on idealized allocation mismatch under stationary observed
proportions, before reclaim and rounding; it is not a bound on request-level
denials or worker starvation. A zero sample count needs an equal-share
fallback. Tiny bursts remain on the scalar path until benchmarks support a
change.

## TLA+ bounded models

| Model | What is explored | Checks |
| --- | --- | --- |
| `Composition.tla` | Two workers, up to three independent budgets; interleaved rank-ordered lock acquisition, refill, commit and reject | Type safety, capacity conservation, ordered ownership, atomic decisions, absence of cyclic lock dependency |
| `Escrow.tla` | Two regions with two workers each; arbitrary conserved rebalances, same-region reclaim, expiry, restart and newer/stale lease installation | Regional hard ceiling, local credit conservation, empty-start global envelope, fail-closed inactive grants |
| `EscrowGate.tla` | Two slots with split publication, validation, scan, prepare and commit | Writer exclusion and preservation of settled credit plus committed spending |

A commit is a single *observable* transition under all selected locks.
This models the intended linearization point but does not verify Java's
incremental writes, exceptions, visibility, or lock releases on all paths.
The composition progress invariant is structural, not a fairness or
starvation-freedom theorem. Escrow uses a common discrete tick and integer
units; actual time sampling and fractional remainders are abstracted away.
The escrow model starts empty and tracks cumulative earned credit; the
arbitrary-subinterval guarantee comes from the Lean trace theorem, conditional
on the runtime refinement.

Three negative configurations intentionally violate the design:
partial commit, credit duplication during transfer, and regional
entitlement expansion. The test runner requires each mutation to fail with
its designated invariant, not just exit unsuccessfully. The positive models
must complete without errors. Finite escrow horizons admit terminal states;
deadlock detection is disabled only in escrow configurations (no liveness
claim).

## Reproduction

Lean 4 is pinned in `formal/lean/lean-toolchain` and requires no Mathlib.
With Elan installed:

```sh
cd formal/lean
lake build --wfail
lake env lean -DwarningAsError=true RatebraidFormal.lean
lake env lean -DwarningAsError=true Synchronization.lean
```

For TLA+, install Java 21 and download
[TLC 1.7.4](https://github.com/tlaplus/tlaplus/releases/tag/v1.7.4).
Verify the release checksum and execute from the repository root:

```sh
bash formal/check-tlc.sh /absolute/path/tla2tools.jar
```

The separate Formal verification workflow runs both; it uploads logs rather
than publishing artifacts or modifying quotas. Inspect the jobs for the
exact PR head. A checked-in specification is not evidence of a successful
proof/check run by itself.

## Local verification evidence

On 19 December 2026 the pinned Lean 4.19.0 compiler and Lake completed
successfully with warnings treated as errors. All 36 theorem declarations
were audited: their kernel dependencies were confined to `propext`,
`Quot.sound` and `Classical.choice`; no `sorryAx` was present.

TLC v1.7.4 (TLC 2.19, rev 5a47802, Java 21) completed both positive
configurations and identified each intended negative-control violation:

| Configuration | Generated states | Distinct states | Outcome |
| --- | ---: | ---: | --- |
| Composition | 3,850,949 | 536,687 | No invariant violations, queue exhausted |
| Escrow | 2,988,763 | 93,875 | No invariant violations, queue exhausted |
| CompositionBroken | — | — | AtomicDecision violated |
| EscrowBrokenTransfer | — | — | LocalConservation violated |
| EscrowBrokenIsolation | — | — | RegionalEntitlement violated |

These are bounded, fingerprint-based TLC explorations, not unbounded
temporal proofs. The source hashes and tool provenance are in
[`formal/LOCAL_EVIDENCE.md`](https://github.com/amrith92/ratebraid/blob/main/formal/LOCAL_EVIDENCE.md).
CI must independently reproduce the results at the reviewed head.

## Next proof obligations

1. Refine the Java virtual-time debt ledger, hot promotion/eviction,
   floating-point bounds and monotonic-clock behavior to the exact model.
   Prove the per-key shadow invariant through every state transition.
2. Refine transactional preflight/commit, mixed locks and generation
   snapshots; prove that one observable admission charges every selected
   budget exactly once, including preferred/overflow alternatives.
3. Formalize lease expiry, fencing, deployment membership, and safe
   cross-generation interval accounting. Do not add a mandatory coordinator.
4. Derive conditional sketch false-denial probabilities for independent
   hashes and fixed burst/rate, and separately validate repeated-key and
   malicious-churn behavior. No unconditional false-denial bound is claimed.
5. Refine proportional escrow ownership and its stationary fluid mismatch
   bound to precise fixed-point rounding; use benchmark and replay evidence for
   convergence, latency and legitimate goodput under migrating skew,
   heavy-tailed traffic and abuse. Do not claim a goodput guarantee when
   legitimate and malicious traffic are indistinguishable.

## Java refinement and migration

The [opt-in ledger and compiler](CONSERVATION_REFINEMENT.md) use exact
residue pairs. The main Lean module now audits 44 theorems.
`timestampOrder` connects lexicographic comparison to integer ordering.
`retryMinimal` proves the first sufficient delay for a positive deficit.
`compiledFloors` extends floor dominance to arbitrary finite lists and
`compiledEnvelope` relates their interval envelope to the omitted parent.
Matcher equality, exhaustiveness and canonical key binding remain compiler
obligations covered by Java tests. `ceilingAnchor` describes the earlier
conservative implementation. `grantResetFloor` bounds the new origin for
a shrinking grant and `fullOwnerExchange` proves credit conservation.

The [synchronization proof and measurements](SYNCHRONIZATION.md) add
34 audited theorems. For a pool of arbitrary size `writerExclusion`
rules out any admitted local inside a completed scan. `withdrawTotal`
proves the cyclic peer loop removes at most the requested amount and
`gatedDebit` proves the net debit equals one permit after reclaim.
The integer argument assumes consistent settled balances and successful
preparation. The Lean work bounds apply to the specified trace model.

The additional gate model checks 320 distinct states with two workers
sharing four initial credits in one budget. No new credits are issued
during this interleaving test. A local debit can race a global snapshot
if the writer skips draining or a worker checks the gate before publishing.
TLC finds a violation of `Conservation` in each deliberately broken model.
These are safety checks. They do not verify JVM scheduling, the JDK
synchronizer implementation, starvation freedom or wall-clock latency.

For incremental reconciliation, Lean checks the loan invariant across
arbitrary finite sequences of bounded refill, local spend, reservation
and refund. It derives exact refund and one-permit commit accounting.
The staged share proof assumes componentwise bounds for each phase.
The visit theorem sums per-budget traversal bounds. Java replays
independently reconstruct earned credit from actual settlement times.

The Incremental TLA+ model explores 1,311 states for a borrower, two
peers, bounded concurrent refill, split local spending and commit or
abort. Removing the selected peer drain or refunding a committed loan
violates conservation. The model assumes one coordinator and projects
a failed sibling as an abort. It does not model JVM memory ordering,
lease installation or a complete Java refinement.

## Pinned rejection

Enable `withPinnedRejection()` on the core or API builder. This opts into fixed-point accounting.
The shortcut applies to one static pinned key, including a plan reduced to one physical budget.
Leased allocations, worker escrow, ordinary keyed storage and multi-budget decisions retain their
locked implementations. The reference gateway's combined route and source check stays atomic.

The first locked finite denial publishes an object containing the effective time, exact delay,
immutable grant and a zero offset. No grant is cached. Until that delay expires, a reader advances
the offset with compare-and-set, or reads the current offset for stale calls. Each hit counts as
one offered and blocked request. The decision is lock-free while the interval is valid. It can
retry after contention. User callbacks and outer lifecycle locks have their own progress guarantees.

Every locked writer closes the object with an atomic exchange before choosing a common transaction
time. A writer advances the ledger once to the final observed time. A late CAS on the retired object
fails. Each publication has a distinct identity, including at the same timestamp. Equality with the
deadline goes through ordinary admission. Nano-time differences require less than half the signed
clock cycle between successive observations. The implementation never orders absolute deadlines.
One new certificate and its atomic offset are allocated per published interval. Short alternating
grant and denial intervals can therefore cost more than sustained rejection.

In the Lean module, `pinnedRetry` proves exact residual retry for every positive deficit and rate.
`pinnedDrain` shows why refill can be deferred through any denied prefix without losing saturation.
`pinnedCursor` bounds the signed offset update. Each successful write advances the cursor or closes it permanently. Under strong compare-and-set
semantics, `cursorMonotone` and `pinnedProbeProgress` bound the number of failed attempts on a
single object by its initial remaining delay in ticks. This rules out an infinite probe loop and
does not bound wall-clock time or completion of a locked fallback.
The proofs assume the locked ledger's integer
deficit and the Java atomic operations' specified semantics. They do not verify JVM bytecode.

The TLC model `PinnedDenial` checks two readers, delayed CAS, stale timestamps, partial admission
failure and a writer against an eager reference clock. The bounded scenario has six ticks after
time zero, one permit worth five units, two units per tick and three locked transitions. Mutations
that recycle the object, skip draining or include the expiry instant must violate refinement.
Run the normal Lean and TLC commands for this directory. Java tests compare every retry with the
locked implementation, exercise wrap and fractional rates, and hold the ledger lock while a
separate reader completes a denial.

## Independent pinned bucket

For one JVM-local aggregate, `Ratebraid.pinned(100, Duration.ofSeconds(1), 25, false)`
creates a full bucket with 25 permits and a 10 ms refill interval. Share the same instance
across all callers. Passing `true` starts empty at construction. Call `checkNanos()` once
per request. Zero grants one permit and a positive result gives the current retry delay.
The period divided by permits must be a positive whole number of nanoseconds.
An invalid interval or overflowing burst horizon fails construction.

This independent bucket has no owner, key, lease, batch, telemetry callback or externally
supplied time. Creating a new instance creates a separate entitlement. Use the existing
conservation ledger when a decision must also debit another budget or survive owner changes.

With interval P, burst B, horizon H = B × P, finish F and sample time t, the remaining credit
in nanoseconds equals H − max(0, F − t). A grant requires at least P credit. It changes F to
max(F, t) + P with an atomic comparison. On conflict the caller uses the observed winner's
value and samples time again. Before a comparison, a second read picks up intervening
grants. A stale clock can authorize an eligible append because the previous grant time
is no later than F. The linearization time is the later of that grant time and the sample.
A second read that would reject or reverse the signed distance instead starts a new
observation. Failed comparisons on a funded schedule use a bounded randomized pause.
A denial reads F before sampling t and writes nothing.
If the old F is still ineligible at t, a first intervening grant could not have been eligible
at any earlier sample. A failed strong comparison implies another grant advanced F.
Individual callers can starve under contention.

Lean proves capped refill, refinement of a successful grant to the kernel's `Step.admit`,
the exact earliest retry and the read-only denial argument in logical time. TLC explores
two contenders pausing between the read, sample and exchange, with full and empty starts.
The negative controls skip comparison, allow a grant one tick early or reject on a stale sample. The model assumes
a monotone clock and atomic operations. Signed Java time differences require idle gaps and
in-flight calls shorter than 2^63 ns, and no pending comparison can span an entire counter
cycle. Tests also exercise signed wrap. The proofs do not cover JVM execution or wall time.

## Conservation when a partition reclaims clipped refill

In a two-class partition with capacities A and B, let x and y be the two balances after
adding each class’s own refill over the same elapsed interval, before capping the balances.
Ratebraid assigns the first class `min(A, x + max(0, y - B))` and applies the symmetric rule
to the second class. Their sum equals `min(A + B, x + y)`. Each class keeps at least the
balance it would receive with independent capped refill. Only excess newly earned credit
can move. A different last observation on the two ledgers causes a conservative independent
refill to establish the next common baseline.

The Java implementation holds the ordered locks, computes both surpluses before advancing
either lane, and retires at most the recipient’s remaining debt. A successful transaction
charges the selected lane and all required independent budgets. A failed transaction can
advance time and refill, but spends no credit. The source limit is unchanged. The sibling
is never debited. The common two-budget path retains rank ordering and deduplication
through the general path for aliases and shared stripes.

The Lean theorems `reclaimReserve`, `reclaimSum`, `reclaimDebt`, `reclaimKernel` and
`reclaimDebit` connect the two balances to one conserved aggregate. `reclaimThreshold`
and `reclaimRetry` characterize the first eligible tick without further spending.
`scheduleOptimistic` verifies the time-ordering rule for the independent grant path.
TLC checks the bounded refill and source-debit model with negative controls for duplicated
refill and partial spending. The model treats each locked transition as atomic. The separate
composition model checks ordered locking. The proofs assume trusted class selection and
do not establish scheduler fairness or Java memory-model correctness.

### Fixed-point storage and grant contention

The fixed ledger stores each sketch timestamp alongside its observation epoch
and count. The residue, when needed, remains indexed by the original cell.
`fixedCellIndex` proves the three field indices cannot alias across cells.
Row construction checks the product before allocation. Rebase walks the timestamp
field only. `integralAdvance` proves that for at most one second at a whole rate
up to one billion permits/s, the elapsed tick product is within the same cap,
gives the exact quotient and leaves the sub-unit remainder unchanged. Fractional
rates and larger gaps retain the general calculation.

The independent schedule may pause after a failed exchange when the witness
is still eligible. The delay uses an independent elapsed-time check bounded by
a fixed iteration limit. It never writes the schedule or decides whether to
admit. The next attempt uses the original admission clock. In the pinned
schedule model the pause is a stuttering step, during which other workers and
time can advance. No bound on real elapsed time or individual progress follows.
