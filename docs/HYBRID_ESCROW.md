# Weighted admission with coordination on local misses

Use `WeightedAdmission` when one request must reserve several independent
integer amounts together. Examples include tenant tokens, GPU work units
and paise. A protocol chooses **where to find free rights**. It must keep
the same request binding, atomic vector hold and measured settlement rules.

| Implementation | Fresh reserve | Failure behavior |
|---|---|---|
| `ExposureLedger` | Pooled PostgreSQL transaction | Requires the book |
| `WeightedEscrow` | Home transaction only | Final decline on a local shortage |
| `HybridEscrow` | Home transaction, then one designated peer on shortage | Unknown peer outcome leaves a resumable pull |
| [`MultiPeerEscrow`](MULTI_PEER_ESCROW.md) | Local first, then one bounded group | Retry the original group on ambiguity |

Use one policy and stable home per request for its lifetime. The API exposes
`reserve`, `status`, `commit`, `settle`, `settled` and `release`. It deliberately
keeps ownership, provisioning, keys and transport outside the application
interface. See [shard setup](WEIGHTED_ESCROW.md) for the immutable plan.

```java
// Two trusted handles in one integration test. In production, the callback
// invokes the peer over an authenticated RPC. Its key stays at that peer.
WeightedAdmission ledger = new HybridEscrow(local, peerIndex,
        miss -> peer.fund(miss, 8, peerSigningKey));
Outcome result = ledger.reserve(intent);
```

A hold permits the application to proceed under its own execution deduplication
rules. A replay can return HELD for work already started. Commit consumes the
entire vector. Settle measures one final vector bounded by the hold. Release
an unused hold. Never change the intent to recover from an ambiguous call.

## Transaction boundaries

1. The home checks its fence and the durable request history. A hit holds all
   coordinates locally. A new shortfall writes a pending pull with the binding,
   canonical costs, donor and exact deficits. No local holds are made on a miss.
2. The home releases its writer lock before calling the peer. The donor checks
   free rights under its own fence. It persists a denial or atomically debits
   the transfer and writes an immutable outbox row. Only then can it sign.
   For batch size b it sends, per coordinate, the lesser of free rights and
   deficit plus (b−1) times the hold. All deficits must fit. Setting b to one
   minimizes the requested movement. A larger batch can drain the donor.
3. The home checks the deployment, endpoints, transfer ID and signature.
   Under its current fence it imports once, checks availability again, writes
   the whole hold or a final decline, and clears the pull in one transaction.
   A competing local request may win during the call. A decline after funding
   leaves imported rights free at the home. A peer denial also triggers a fresh check.

The local decision transaction linearizes the hold or decline. The separate
donor debit transfers ownership before that decision. There is no atomic
cross-store snapshot and no guarantee that all pooled rights are reachable.
A cluster with more than two homes still contacts only its selected peer.
There is no background polling in this policy. Frequent misses, including
sustained exhaustion, can drive coordination to 100% of fresh requests.
[Miss suppression](MISS_SUPPRESSION.md) is an optional wrapper for workloads
that tolerate bounded conservative declines after a confirmed refusal.
The serial pooled-equivalence result below applies to ordinary hybrid admission.
With suppression, it also requires that skipped requests remain unfundable.

The peer adapter must authenticate the sender, authorize the deployment,
bound call times, and return an empty response **only** for a durable refusal.
Throw on timeout or ambiguity. An empty status means no final decision yet.
Retry the same intent, home and donor to resume the original pull. Concurrent
retries can repeat an RPC. Reopening or handing off the original durable
history preserves deduplication. Never remint an unanswered transfer. Reserve
the `pull.` ID prefix for hybrid transfers. Protect signing keys and retain
all deduplication records while replay is possible. No automatic collection,
peer discovery, execution deduplication or RPC implementation is provided.

## Conservation and cumulative regret

For each budget, free + held + spent + in flight equals authorized issuance,
including explicit renewals. A grant cannot draw from in-flight or held stock.
The abstract model assumes atomic fenced stores, authenticated immutable
tickets and no rollback of durable history. `Weighted.lean` proves the invariant
for all reachable accounting states. `Hybrid.lean` proves the export and
import/recheck steps and models one durable transfer ID across duplicate
delivery, retries and crashes. This is a model proof. Java, SQL and transport
implementations require separate validation.

With stable home stock x, donor stock y and request w, the peer can cover
the deficit exactly when x+y covers w componentwise. Any batch covering
the deficit leaves x+y−w after admission. Settlement restores the difference.
By induction, for two homes, immediate reliable funding, no other transfers
or races, and settlement before the next request, the number accepted matches
pooled greedy admission in the same order for the entire workload
(`serialExact`). This property also permits variable costs and switching homes.

For a fixed workload and delay schedule, define a state to include the remaining
events, ownership, pending tickets and open holds. A legal edge earns g jobs.
Let V be the best feasible future completion count, zero at terminal states.
For any legal edge s → u, V(s) ≥ g + V(u). Along the online path,

```text
OPT − A = sum over edges [ V(s) − g − V(u) ].
```

The sum telescopes even when the optimal path reaches different inventories.
Any upper potential satisfying the edge inequality and zero terminal value
also bounds regret (`cumulative`). The identity requires the suffix values
for equality and is not an online algorithm. The single-decision minimax
guarantee in `Regret.lean` compares alternatives at the same stock. Adding
those radii would omit future effects of stock changes.

An observable upper bound uses a nonnegative projection of the costs. Suppose
every completed job consumes at least w > 0, every hold requires at least
w + e, and B covers all authorized issuance. Score only retained jobs.
At the last successful reserve the previous jobs already account for at
least w each. For T offers, A successes, and M attempts with a miss covering
all unsuccessful offers, the positive part of cumulative regret satisfies

```text
R ≤ min(M, max(0, min(T, floor(max(0,B−e)/w)) − A)).
```

This bound permits arbitrary delays and concurrent holds. Zero-cost jobs
require another projection or just the offer count. For the replay, tokens
+ 8 × work gives B = 22,400. Both actual vectors cost 56 and every hold
costs 88. Even a clairvoyant policy can admit at most 399 of 400.
At the last grant, k live holds imply 56 × OPT + 32 × k ≤ 22,400.
If the last window has any grants, its last granting home has at least
`min(depth, max(1, smallest positive home demand in that window − total declines))`
live holds including the new one. Otherwise subtract the entire last window.
This tightens the cap to 395 at depth eight for balanced and burst, and
at most 398 for skew, reverse, trap and shock. The analysis script uses
these conservative caps. PostgreSQL is an observed competitor, not OPT.

There is no universal sublinear guarantee when deadlines prevent a miss reply.
In each independent epoch allocate 4m new unit rights before an unpredictable
burst. Allow prepositioning with the same delay for both policies. Direct all
demand at the less stocked home, with no more transfers able to arrive by the
deadline. An online policy serves at most 2m. A clairvoyant one retaining a
unit at the other home serves 4m−1. The gap is at least N(2m−1) over N epochs,
with equality for the balanced split in this game (`linear`, `balancedTight`).
This example assumes separate epoch budgets and an adaptive adversary.
Waiting for funding trades that deadline risk for latency.

## Reproduce

Run from the repository root with Lean 4.19.0, Java 17 or 21 and Python 3.10+.

```sh
bash formal/weighted/verify.sh
./gradlew :exposure:check --rerun-tasks --console=plain > replay.log
python3 formal/weighted/summarize.py replay.log
```

Use the [replay design](WEIGHTED_ESCROW.md#online-replay) to interpret the
CSV and Markdown. Five trials on shared runners capture timing variability.
PostgreSQL uses loopback with fsync. The peer call is in process with separate
SQLite WAL stores, durable writes and signatures. The delayed variant sleeps
2 ms once per call. The comparison includes different storage and driver costs.
It does not measure a production network or open-loop queueing.
