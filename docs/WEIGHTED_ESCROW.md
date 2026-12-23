# Distributed weighted escrow

The experimental `:exposure` module provides two execution paths for the
same integer charge vector. [ExposureLedger](EXPOSURE.md) pools rights in
PostgreSQL. `WeightedEscrow` partitions them across independent local SQLite
stores. Every request, including retries and settlement, goes to its stable
home. While disconnected a home can spend only the rights it already owns.
There is no remote quota check or distributed commit on the admission path.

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
that must each reserve before execution. There is no partial settlement.
These cumulative budgets do not model automatically returned concurrency slots.

Available + held + committed across shards, plus exported rights still in
transit, equals initial issuance plus unique grants for each budget.
`balance().authorized()` on one shard is its current share including spent
and held. Local reads collected at different times are not a global snapshot.
A local decline persists for that request even if rights arrive later.
Use a new attempt only when it is safe to do so at the business layer.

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
cd formal/weighted
java -cp "$TLA_JAR" tlc2.TLC -config Distributed.cfg Distributed
```

Lean proves algebraic conservation and all-or-none admission over arbitrary
coordinates assuming legal transitions. TLC checks the protocol with two
homes, two weighted dimensions, one home-bound request per shard, one grant,
one transfer, crashes and up to two generations per shard. In temporary
copies of the configuration, set Fault to partial, replay, stale, grant or
refund. Each must violate Safe. The proofs assume atomic local transactions,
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
