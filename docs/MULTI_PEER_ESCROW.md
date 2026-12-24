# Bounded multi-peer escrow

Use `MultiPeerEscrow` when one peer can run dry while other homes retain
unused rights. Each request first tries the same durable local transaction
as [single-peer hybrid](HYBRID_ESCROW.md). A local hit makes no peer calls.
Only a fresh local miss chooses a donor group. Each donor can contribute a
different part of the vector. No quota service or background poll is required.

## Four-home example

Use the [immutable plan and shard setup](WEIGHTED_ESCROW.md). Route the
intent to its stable home. For home zero and three trusted donors, a
two-peer cap creates groups [1, 2] and [3]. This example uses an in-process
adapter. In a deployment, authenticate both ends, enforce RPC deadlines,
and keep each key on its own donor.

```java
HybridEscrow.Peer peer = miss -> {
    int d = miss.donor();
    return shards[d].contribute(miss, 8, signingKeys[d]);
};
var route = new MultiPeerEscrow(shards[0], List.of(1, 2, 3), 2, peer,
        15, Duration.ofMillis(25));
WeightedAdmission ledger = route;
Outcome result = ledger.reserve(intent);
```

Create one long-lived route per home. The shorter constructor ending at
`peer` disables suppression. Use `contribute` at every donor. The older
`fund` endpoint requires the whole shortfall and cannot combine fragments.

- **AI inference.** A request still needs 1,024 tokens and four work units
  after the local check. Donor 1 has tokens but no work. Donor 2 sees only
  the remaining four work units. If both reply, the home imports both
  vectors and rechecks every limit in one transaction. Measure and settle
  the final usage at the home.
- **Payment exposure.** Suppose the home needs another ₹450 of beneficiary
  capacity and has enough account capacity. With batch one, donors may
  supply ₹300 and ₹150, represented as integer paise. If only ₹300 arrives
  and the group is exhausted, those rights become free at the home. The
  declined payment holds nothing. An authorized new payment can use the
  rights. Retrying the original ID returns its durable decline.

See the [payment and inference walkthroughs](MISS_SUPPRESSION.md) for
execution deduplication, settlement, refund and grant handling.

## Coordination and failures

The ordered distinct donor list and peer limit define a route. Partition
it into consecutive disjoint groups of at most K donors. The home rotates a
durable cursor on fresh misses, even suppressed ones. The existing mail table
stores one cursor per route and a pending pull containing the group index,
route fingerprint, original binding, cost and deficit vectors. No migration
is needed. Keep routing configuration stable across retries and upgrades.

Each reserve invocation contacts at most K peers sequentially, stopping
as soon as the collected tickets cover the initial shortfall. A donor
transfers only free balances. If it cannot cover the whole shortfall, it
can batch surplus only on missing coordinates it contributes to. A full
donor may also batch other requested coordinates. Each ticket is keyed by
sender and transfer ID, signed after durable debit. No local writer lock
spans an RPC.

A lost or invalid response stops the invocation. Throw on ambiguity.
Retrying replays the same group from its first donor with the original
deficit. Earlier answers are durable. Retries cannot expand the donor set,
but repeated invocations can repeat network calls. There is no finite
lifetime RPC bound under arbitrary failures. The home verifies each
response, imports unseen tickets and records the final all-or-none hold
or decline together. A race can consume local stock before the recheck.
Outbox redelivery is safe. Never reclaim a transfer on timeout.

Each group optionally has one volatile [refusal hint](MISS_SUPPRESSION.md).
Only a complete round with zero contributions and a final decline arms
that group's hint. A positive contribution cannot arm it. Smaller or
incomparable shortfalls probe. Pending, ambiguous requests always resume.
Per-route hint storage is proportional to group count times vector width,
in addition to durable request and transfer histories.

## Recovery bounds

Let P be the configured donor count, G = ceil(P/K) the number of groups,
S the maximum consecutive skips per group (zero when disabled), and D the
hint lifetime measured from probe start. Consider a serial stream of fresh
IDs with the same feasible cost vector. Start at recovery with sufficient
combined free rights. Assume stable ownership and routing, reliable calls,
no competing spend or outgoing transfers, and retention of earlier imports.

- Within a group the residual in each coordinate is the positive part of
  the starting shortfall minus the sum of donor free rights. A complete
  sweep therefore suffices if each contributing group is reached.
- Every G fresh misses visit each group. A stale refusal can suppress at
  most S visits to a useful group. Once visited without suppression it
  contributes to every outstanding coordinate it can cover. A group that
  has nothing useful cannot become necessary later as the shortfall shrinks.
  A hold is reached within **G × (S + 1) fresh attempts**, including the
  successful attempt. The bound is tight when the only useful donor is in
  the last group and all S skips occur before expiry.
- If the next selection occurs within I time units, subsequent fresh
  selections are also at most I apart until success, each peer call takes
  at most L, and final local work takes C, the elapsed bound is
  **D + G × I + K × L + C**. At expiry a full rotation suffices. I includes
  the intervening work. No timer initiates requests. An unbounded partition,
  unrelated traffic advancing the cursor, or changing stock invalidates
  the recovery claim. Conservation still applies under the storage and
  authentication assumptions.

For three donors, K = 2 and S = 15 the count bound is 32. One donor per
miss takes up to 48 fresh attempts but generates fewer calls per miss.
K = 3 can reach the whole pool in one unsuppressed attempt. Choose the
limit using both call volume and completion latency.

The Lean models in `formal/weighted/Peers.lean` verify the collection and
sweep invariants, sender-scoped accounting, atomicity, rotation, bounded
skips and timing arithmetic. They assume trustworthy local transactions,
unique delivery accounting and valid messages. They do not prove the Java
implementation, network or database correct.

## Reproduce

```sh
bash formal/weighted/verify.sh
for d in 0 2; do
  RATEBRAID_PEER_DELAY=$d ./gradlew :exposure:test --tests '*PeerReplayTest' --rerun-tasks --console=plain > "peers-$d.log"
done
python3 formal/weighted/peers.py peers-0.log peers-2.log
```

The replay uses four homes, 400 offers per trial, ten windows and up to
eight outstanding holds per client, draining between windows. The three
budgets, holds and alternating measured costs follow the [two-home replay](WEIGHTED_ESCROW.md#online-replay).
Balanced traffic offers 10 per home per window. Skew offers 34/2/2/2.
Reversal switches the hot home to 2 after six windows. Burst switches
after five skewed windows to 120 on home 2, followed by four windows of
2/14/2/2. Overload halves each budget under skew. Split places tokens,
work and bill rights exclusively on homes 1, 2 and 3 respectively before
timing, then routes every job to home 0. This last case deliberately tests
a topology inaccessible to a single designated peer.

Each mode gets one warmup and five timed trials per profile with rotating
order. Fixed uses the next donor on a ring. FixedQuiet adds suppression.
K1, K2 and K3 use cyclic donor order with the same 15-skip, 25 ms policy
per group. All use batch eight. PostgreSQL runs on loopback with fsync,
and separate SQLite WAL stores exchange signed tickets in process. The
delay flag adds 0 or 2 ms to each peer call. Reserve coordination counts
attempts making any call. Total calls per 100 attempts can exceed 100.
Latency is closed-loop and includes FIFO waiting through settlement for
successful attempts. Setup, window barriers and external work are excluded.
