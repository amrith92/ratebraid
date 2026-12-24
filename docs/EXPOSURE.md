# Weighted exposure ledger

See [distributed weighted escrow](WEIGHTED_ESCROW.md) for independent local stores, signed transfers, token and inference budgets.

The experimental `:exposure` module is a separate, source-only Java 17 library.
It uses JDBC and a shared PostgreSQL primary. The gateway and rate/burst limiter
are unchanged. Each operation takes a database round trip and serializes on one
book. Use it to model small exact spending envelopes where durable recovery
matters. There is no bounded-memory or throughput claim for this path.

## Setup

Use a dedicated schema, a trusted search path and a pool returning fresh
auto-commit connections. Apply [exposure.sql](../exposure/src/main/resources/exposure.sql)
once as schema owner. Create a separate worker role with only schema usage and
the [worker grants](../exposure/src/main/resources/worker.sql). Keep authority
credentials outside the worker. The worker needs a column update privilege
for SELECT FOR UPDATE. Its only updatable book column is a dummy marker.
Use the PostgreSQL JDBC driver supplied by the application.

Put every overlapping budget in the same book. The control plane uses unique
book and owner identifiers and persists the issued fence. Bootstrap once.

```java
var admin = new ExposureAuthority(authorityPool);
var fence = admin.create("INR-2026", "node-A");
admin.provision(fence, "operations", "count", FIXED, 100);
admin.provision(fence, "bank", "INR-paise", RENEWABLE, 10_000_000L);
admin.provision(fence, "account.47", "INR-paise", FIXED, 5_000_000L);
admin.provision(fence, "beneficiary.18", "INR-paise", FIXED, 2_000_000L);
```

The examples use `io.ratebraid.exposure`, nested types from
`ExposureLedger` and static imports from `ExposureAuthority.Mode`.
A trusted service constructs one canonical intent per transfer. Use a stable
opaque request ID and a binding such as a digest of the canonical instruction,
including amount, currency, destination and policy version. Identifiers allow
1–128 ASCII letters, digits or characters in `_.:-`. Keep personal data out.
Every charge is a positive long in the budget's declared unit. Combine
duplicate targets with checked addition before calling. For bulk operations
derive total costs from all payment lines and charge count by line as needed.

```java
var ledger = new ExposureLedger(workerPool, fence);
long paise = 1_000_000L;
var payment = new Intent("transfer.74", instructionDigest, List.of(
        new Charge("operations", "count", 1),
        new Charge("bank", "INR-paise", paise),
        new Charge("account.47", "INR-paise", paise),
        new Charge("beneficiary.18", "INR-paise", paise)));
var outcome = ledger.reserve(payment);
if (outcome == Outcome.HELD) {
    ledger.commit(payment);
}
```

## Lifecycle and safety

* Reserve validates the full vector and persists HELD or DECLINED. Declines
  debit nothing and remain declined after renewal. Malformed or unknown
  targets fail without a decision. Request IDs are scoped to the book.
* Commit turns a hold into irreversible spend. For metered resources,
  `settle(intent, usage)` consumes the actual vector and returns unused
  capacity in the same transaction. The [settlement and upgrade guide](WEIGHTED_ESCROW.md#metered-settlement)
  applies to both backends.
* Release returns a hold to
  available capacity only when execution has been ruled out. Neither operation
  changes a different terminal outcome. Holds never expire on a timer.
* After any ambiguous result, retry the same operation or use
  `ledger.status(payment)` with the same binding and costs. A reserve replay
  returns current state. Repeating commit or release returns its existing
  result. Never treat a repeated receipt as a new instruction to pay.
  Reconcile unknown outcomes. A missing status during a race cannot prove
  that a delayed reservation will never arrive.
* No clock replenishes capacity. Only the control plane may add a positive
  increment to a RENEWABLE budget after independent approval. Use the approval
  ID exactly once per book. Identical replays are no-ops. Changed payloads,
  stale fences and signed-long overflow fail. A fixed budget never grows.
* Transfer ownership by comparing the expected owner and generation under
  the same row lock. Each transfer advances the generation, even on return
  to a previous owner. A retry for the current successor returns its fence.
  Old owners cannot mutate the book after transfer. The successor can
  finish outstanding holds. No credits move between books.

```java
admin.renew(fence, "approval.9", new Charge("bank", "INR-paise", 200_000L));
var next = admin.transfer(fence, "node-B");
var successor = new ExposureLedger(workerPoolB, next);
var recovered = successor.status(payment);
```

For each budget, available + held + spent equals initial capacity plus
distinct authorized increments. Reserve moves available to held only after
all checks. Commit moves held to spent. Release reverses a hold. The book
lock covers the fence check, replay lookup and all writes through commit.
A rollback leaves no partial debit. No released funds are counted as spend.
A bank-wide ceiling bounds total committed principal only if the trusted
integration charges every instruction in full against that ceiling.

## Limits of the model

* Use one authoritative database history with durable commits, fsync and
  failover that cannot lose acknowledged writes or admit two primaries.
  Never fork, restore stale state, recycle a book ID or prune receipts while
  replays are possible. Retained history grows with requests and grants.
* Fences protect cooperating clients against stale ownership. They are
  public concurrency tokens. Authenticate owners and administrators separately.
  The service must prevent direct SQL writes, unauthorized grants, omitted
  budgets and fabricated amounts. The role template limits accidental
  privilege use. A compromised database writer can violate the model.
* The ledger cannot atomically execute a payment on an external rail.
  Use a durable dispatch record and downstream idempotency keyed by book
  and request, or reconcile committed instructions before dispatch.
  Enforce fencing at the external system if it can act independently.
  Keep capacity consumed on uncertain outcomes. There is no fraud
  classifier, production payment integration or automatic compensation.

Run `./gradlew :exposure:check` as an unprivileged user. Tests start disposable
PostgreSQL instances, including a database restart with retained data.

### Bounded verification

[Exposure.tla](../formal/exposure/Exposure.tla) explores three overlapping
instructions with four budgets, one renewable grant and three ownership
generations. It compares held and spent balances against the request history
and checks the authorized ceiling and fencing. Each database transaction is
one action. Rollback, recovery and identical retries are assumed to stutter.
This checks the abstract transition system within these bounds. JDBC isolation
and durability remain database assumptions tested separately.

From `formal/exposure`, run the following with the TLA+ tools jar.

```sh
java -cp "$TLA_JAR" tlc2.TLC -config Exposure.cfg Exposure
```

The default configuration explores 516 distinct states. To exercise negative
controls, change the value of `Fault` in a temporary copy of the configuration
to `"partial"`, `"replay"` or `"unfenced"` and rerun with that copy.
Each must violate `Safe`.
