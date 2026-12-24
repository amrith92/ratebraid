# Distributed weighted escrow

The experimental `:exposure` module provides pooled and distributed execution paths for the
same integer charge vector. [ExposureLedger](EXPOSURE.md) pools rights in
PostgreSQL. `WeightedEscrow` partitions them across independent local SQLite
stores. Every request, including retries and settlement, goes to its stable
home. While disconnected a home can spend only the rights it already owns.
Plain escrow has no remote admission dependency. The optional
[hybrid policy](HYBRID_ESCROW.md) contacts a designated peer on local misses.
Use [bounded miss suppression](MISS_SUPPRESSION.md) to reduce repeated refusals
under overload. The guide walks through a payment and an AI inference job.

See [joint costs, transfer delays and exact FIFO cover](ESCROW_DELAY.md) for the
conditional utilization bound, proof and opt-in burst controller.

## Example

Use a globally unique deployment ID, an ordered list of independent Ed25519
shard public keys, and a separate approval public key for renewable budgets.
Use exactly the same immutable plan on every member. The following snippets
use the classes in `io.ratebraid.exposure`, nested records from
`ExposureLedger` and `EscrowPlan`, and the constants of `ExposureAuthority.Mode`.

```java
var plan = new EscrowPlan("deployment.74", List.of(eastKey, westKey), List.of(
    new Budget("tenant.47.tokens", "token", 500_000, RENEWABLE),
    new Budget("gpu.pool", "work", 80_000, FIXED),
    new Budget("tenant.47.bill", "INR-paise", 100_000, FIXED)), issuerKey);

// Trusted provisioning, once on each independent volume. Persist the fence.
var first = WeightedEscrow.initialize(volume, plan, index, ownerId);
var intent = new Intent("job.12", instructionDigest, List.of(
    new Charge("tenant.47.tokens", "token", 4096),
    new Charge("gpu.pool", "work", 12),
    new Charge("tenant.47.bill", "INR-paise", 75)));

// Route by plan.home(intent.request()). The wrong home fails closed.
try (var local = WeightedEscrow.open(volume, plan, index, first)) {
    if (local.reserve(intent) == Outcome.HELD) {
        local.commit(intent);
    }
}
```

Use one long-lived handle per active owner. Keys and cost vectors come from
trusted application policy. Bind the request to a digest of the canonical
operation including tenant, model, limits and policy version. Issue stable
request IDs server-side. Client-selected routing can concentrate load.
Commit consumes the entire vector. For uncertain inference costs, enforce
a hard upper bound before starting work or use separately identified chunks
that must each reserve before execution. Settle measured usage once per reservation.
These cumulative budgets do not model automatically returned concurrency slots.

Available + held + committed across shards, plus exported rights still in
transit, equals initial issuance plus unique grants for each budget.
`balance().authorized()` on one shard is its current share including spent
and held. Local reads collected at different times are not a global snapshot.
A local decline persists for that request even if rights arrive later.
Use a new attempt only when it is safe to do so at the business layer.

## Metered settlement

Both backends accept the same explicit, final usage vector. In this example
the earlier reservation for 4,096 tokens, 12 work units and 75 paise has
already succeeded. Replace the full commit above with this call after
obtaining authoritative final measurements.

```java
var actual = List.of(new Usage("tenant.47.tokens", "token", 2500),
                     new Usage("gpu.pool", "work", 9),
                     new Usage("tenant.47.bill", "INR-paise", 53));
local.settle(intent, actual);
var saved = local.settled(intent);
```

The transaction releases the full hold, records the measured spend and
returns 1,596 tokens, 3 work units and 22 paise to the respective budgets.
Supply each reserved budget once, in its original unit, including explicit
zeros. Missing, repeated, negative, wrong-unit or over-limit measurements
fail atomically. `commit(intent)` is equivalent to settling at the full
reservation. A retry must match the persisted usage even after a handoff.
`settled` returns a budget-sorted list only for a committed intent. A release
and a zero-cost settlement have different terminal states.

Always enforce the reserved ceiling during execution. If final usage is
uncertain, keep the hold until reconciliation. Never let a client report
unverified usage. An overrun rejected after execution cannot undo real work.

For **existing pre-settlement data**, stop old writers, apply
[settlement-upgrade.sql](../exposure/src/main/resources/settlement-upgrade.sql)
once in an offline transaction on every store, then reapply
[worker.sql](../exposure/src/main/resources/worker.sql) on PostgreSQL.
Earlier commits consumed the full charge. The migration backfills that
amount. Fresh installations already include the new schema.

## Observed-demand redistribution

Run the following on a separate control loop at comparable intervals.
The application pairs shards and transports their authenticated samples
and signed tickets. Admission, settlement and retry never call this loop.

```java
var a = east.sample(round, previousEast);  // null on first observation
var b = west.sample(round, previousWest);
var outbound = east.redistribute(a, b, eastPrivateKey);
var inbound = west.redistribute(b, a, westPrivateKey);
previousEast = a;
previousWest = b;
// Deliver each present ticket to its destination using receive(ticket).
```

For larger fleets rotate disjoint pairs. Use the same strictly increasing
positive round number on peers, including across restarts. Reserve transfer
IDs beginning with `demand.` for the controller. Skip missing peers and
resume delivery from the outbox after failure. Do not interpret a missing
response as permission to mint or refund rights. A duplicate control round
can return empty even though a ticket is awaiting delivery.

* A sample reads local free balances and new charge rows using the prior
  SQLite row ID cursor. Each request contributes once. Committed work uses
  actual cost, declined and pending work use the requested bound, released
  work contributes zero. A later settlement does not revise an earlier
  sample. The controller retains the largest reservation seen this window
  and saturates its demand counter on overflow.
* When a peer has less than two observed windows of demand plus one peak
  reservation left, divide the free pool above the two peaks in proportion
  to observed demand. Cap the recipient target at four windows plus its peak.
  Ignore sub-peak adjustments unless the peer is below its peak. Skip a
  coordinate for one window when relative demand changes direction.
  These heuristics estimate future demand without seeing upcoming requests.
* Under the donor fence, recheck current free rights, retain the observed
  donor peak and atomically record the transfer, debit and per-peer round.
  A failed guard cancels the entire offer. Each accepted ticket has the
  same replay and recovery rules as a manual transfer. Only free balances
  can move. An outstanding hold remains at the request home.
* Sampling uses a local transaction and can contend with requests. Persist
  samples outside the hot path. After a handoff or database maintenance
  that changes SQLite row IDs, start a new baseline with null, discard its
  historical demand and begin fresh intervals. Keep the round counter
  monotonic. A first scan reads retained history. Protect the signal from
  fabricated demand and constrain pair selection to permitted peers.
  The controller assumes neither prompt delivery nor accurate demand for
  safety. Delayed tickets can lower utilization or cause oversupply.

## Moving rights without double spending

The initial split is equal, with remainder units going to the lowest indices.
A transfer moves a whole vector of **free** rights, including fixed rights.
A fixed budget cannot gain new global issuance. Held and spent rights stay put.

```java
var move = new WeightedEscrow.Transfer(0, 1, "move.91", List.of(
    new Charge("gpu.pool", "work", 800),
    new Charge("tenant.47.tokens", "token", 3200)));
var ticket = east.send(move, eastPrivateKey);
// Deliver the immutable ticket over an application-provided transport.
boolean firstDelivery = west.receive(ticket);
```

1. The sender atomically reduces its local shares and writes an immutable
   outbox entry keyed by source shard and transfer ID. Only after durable
   commit does it sign the plan, endpoints, ID, units and amounts.
2. Deliver at least once. On signing, transport or acknowledgement failure,
   resend the same vector and ID with the correct key. Recover sends from
   `outbox(null, 100)`, then page after the last transfer ID. Periodically
   rescan from the beginning to catch concurrent inserts before the cursor.
   No timeout refunds rights. Lost traffic can strand them indefinitely.
3. The receiver verifies the signature and destination before atomically
   crediting all coordinates and recording the inbox entry. Duplicate
   delivery is a no-op. A transfer ID cannot be reused for a different
   destination or vector on the same sender. A return uses a fresh transfer.
4. Only the separate approval authority calls `WeightedEscrow.approve(plan,
   grantId, increment, authorityPrivateKey)`. Deliver the result to shard zero
   via `renew(grant)`. The issuer tracks global lifetime issuance separately
   from local rights to reject overflow even after transfers. Grants can then
   move by the same transfer protocol. There is no automatic refill.

## Failure and trust boundary

Each shard serializes writes with BEGIN IMMEDIATE before reading its owner
and generation. SQLite uses local WAL and FULL synchronization. A process
handoff calls `handoff(successorId)` and passes the returned fence to the
successor on the **same durable history**. Persist the expected predecessor
and proposed successor before initiating handoff. After an ambiguous response
try opening with the successor and incremented generation, then reconcile
against the authoritative store. Old handles fail their next transaction.
A valid ticket from an earlier owner remains deliverable after handoff.

Provision one history per shard exactly once. The initializer refuses an
existing file, but cannot detect a second independent copy on another host.
Never clone a live store, restore stale state, fork signing keys or bootstrap
again on missing storage. Use an externally fenced, exclusively mounted
volume for host replacement. Never share WAL files over a network filesystem.
If the durable history cannot be recovered or fenced, stop using that share.
There is no automatic failover, topology change, or partition-time reclaim.
Authority credentials, signer and local database must be protected. A
compromised signer can fabricate tickets. The fault model covers crashes,
delays and replay by transport, not Byzantine storage or issuers.

Only the service should expose admission and settlement to workers. Keep
handoff and transfer signing in a trusted control path. Receipts, inbox and
outbox grow with history. External effects still need downstream idempotency
and reconciliation. See [the ledger lifecycle](EXPOSURE.md) for details.

## Verification and measurements

Run `./gradlew :exposure:check --rerun-tasks` as a non-root user. The tests use
temporary storage and PostgreSQL. They include a JVM halt mid-transaction
and immediately after a durable reservation. To reproduce the model checks
from the repository root run the commands below with Lean 4.19 and TLC.

```sh
lean -DwarningAsError=true formal/weighted/Weighted.lean
lean -DwarningAsError=true formal/weighted/Delay.lean
lean -DwarningAsError=true formal/weighted/Joint.lean
python3 formal/weighted/matrix.py "$TLA_JAR" formal/weighted
cd formal/weighted
java -cp "$TLA_JAR" tlc2.TLC -config Distributed.cfg Distributed
```

Lean proves algebraic conservation and all-or-none admission over arbitrary
coordinates assuming legal transitions. TLC checks the protocol with two
homes, two weighted dimensions, one home-bound request per shard, one grant,
one transfer, crashes and up to two generations per shard. In temporary
copies of the configuration, set Fault to partial, replay, stale, grant,
refund, repeat, over or torn. Each must violate Safe. The proofs assume atomic local transactions,
stable storage and authentic messages. They do not establish a full Java
refinement or liveness under permanent partition.

`WeightedReplayTest` runs two closed-loop clients against one pooled PostgreSQL
book, one local SQLite store, two equal shards, and a planned transfer under
skew. It rotates mode order, excludes a warm-up, then records five repetitions
of 400 requests with alternating charges. The planned mode knows the exact
future deficit and pays for one signed transfer before processing. It gives
an optimistic reference for utilization. It omits network delivery time.
The single-store control uses the same client assignments and SQLite driver.
These are same-host integration measurements. The database engines, storage
paths and synchronization differ. Do not attribute all differences to escrow.

Log lines starting with WEIGHTED_CSV contain trial, requests on client zero,
mode, committed count, run time, transfer time, all-request p50 and p99,
then successful p50 and p99. Durations are nanoseconds. Compute successful
throughput as committed count divided by run time plus transfer time in
seconds. Inspect acceptance alongside both latency distributions.


### Online replay

Run `./gradlew :exposure:test --tests "*AdaptiveReplayTest" --rerun-tasks`.
Each profile uses two closed-loop clients and ten windows totaling 400 requests.
Both stores reserve 48 tokens, 5 work units and 10 paise per intent.
Actual costs alternate between (40, 2, 8) and (24, 4, 6), with the starting
phase varying by trial. Capacity equals the exact total measured demand.
The final reservations can still fail if the available balance covers actual
cost but falls short of the requested maximum.

PostgreSQL pools capacity. Static uses equal escrow shares. JointLag uses
paired feasible costs. MinimaxLag minimizes one-decision worst-case regret
under unrestricted demand. EstimateLag uses inferred demand caps. These
three deliver each ticket after the next window. Pull1 borrows the exact
deficit on a local miss. Pull8 also requests up to seven more holds. Pull8Delay
adds a 2 ms sleep per call. No pull mode runs background ticks.
Only the generator sees the trace. A
warm-up precedes five timed trials in rotating order. Two clients each
retain up to one or eight live reservations, draining their FIFO between
windows. Declines leave the queue intact. At depth eight the duration of a
success includes time spent waiting behind other reservations.

Balanced, 90/10 skew, reversal after six windows, alternating 95/5 and
seeded jitter use 40 requests per window. Burst and trap use five 90/10
windows, then 120 requests to the hot home or 180 to the donor, followed
by four windows of 20 or five at the opposite home. Shock places a 100/20
spike in either direction in window five or six, with five 32/8 windows
and four 10/10 windows. These are synthetic stress cases. The controller
runs between windows, with time included in elapsed duration. Request
latency excludes inter-window waiting and external execution.

ADAPT_CSV (depth one) and PIPE_CSV (depth eight) list trial, profile,
mode, completions by home (two),
tokens used, work used, paise used, elapsed ns, reserve p99 ns, successful
reserve-through-settle p99 ns, all-attempt p99 ns, total and longest control
tick ns, then transfer count. Divide measured usage by 12,800, 1,200 and
2,800 respectively. Use all-attempt and successful latency alongside
utilization. A lower successful p99 alone can result from more declines.

MISS_CSV lists depth, trial, profile, mode, peer calls and funded calls.
Coordination frequency divides synchronous contacts by attempts, including
denials. Every pooled admission contacts PostgreSQL. Local settlement and
background transfers are separate. A funded call can still end in decline.
