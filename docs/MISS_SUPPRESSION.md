# Suppressing repeated escrow misses

A depleted gateway can pay for a peer round trip on every rejection. Wrap
[hybrid escrow](HYBRID_ESCROW.md) in `MissSuppression` when a brief period
of conservative declines is acceptable. Local hits still use only the home
ledger. Keep ordinary hybrid admission when each fresh miss must consult
the peer, or use [the pooled ledger](EXPOSURE.md) for a common decision point.

## Enable it

Use the [same plan and stable home](WEIGHTED_ESCROW.md) for every retry.
Use one long-lived wrapper per home and donor, shared by the workers serving
that route. The examples use `io.ratebraid.exposure`, nested types from
`ExposureLedger` and `EscrowPlan`, the constants of `ExposureAuthority.Mode`,
`java.time.Duration` and `java.util.List`.

```java
// In-process example. The private key stays on the donor in a real deployment.
var route = new HybridEscrow(home, donorIndex,
        miss -> donor.fund(miss, 8, donorSigningKey));
var gated = new MissSuppression(route, 15, Duration.ofMillis(25));
WeightedAdmission ledger = gated;
```

The batch size controls how much the donor offers. The other two settings
limit how long to trust a refusal. The adapter must authenticate both ends,
bound RPC time and throw on ambiguous replies. Never convert a timeout to
an empty response.

| Event | Decision |
|---|---|
| Existing result | Return the durable outcome. No peer call or skip credit consumed. |
| Unresolved pull | Retry the original transfer ID even during suppression. |
| Fresh request fits | Hold all coordinates locally. |
| Fresh miss lacks a matching refusal | Contact the designated donor without holding the home lock. |
| Confirmed refusal and final local decline | Remember the original deficit vector and start time. |
| Fresh matching miss while credits and time remain | Persist a final decline without creating a pull. |
| Count exhausted, time expired or deficit changed to an easier or incomparable one | Probe again on the next such miss. |

A new shortfall matches only if it requires at least as much of **every**
previously missing budget in the same units. For example, after a refusal
for 400 tokens and 2 GPU units, a deficit of 500 and 2 can be skipped.
A deficit of 500 and 1 must probe. If the donor's free stock never increased,
a matching deficit cannot fit. This reasoning uses the shortfall after the
local check, even when the request weights are identical.

The wrapper retains at most one vector and counters, separate from the durable
ledger's request history. It forgets the hint on restart. A newer probe
supersedes earlier replies. A positive reply clears suppression. RPC errors
do not arm it. Separate wrappers have separate limits. Already concurrent
calls can all reach the donor. This policy provides no outage circuit breaker.

## Payment walkthrough

Suppose a payment service enforces a fixed ₹50,000 account allowance and
a fixed ₹5,000 beneficiary allowance for one authorization period. Provision
both on the same plan. Charge integer paise to avoid rounding.

```java
var limits = List.of(new Budget("account.7", "INR-paise", 5_000_000, FIXED),
                     new Budget("beneficiary.9", "INR-paise", 500_000, FIXED));
var payment = new Intent("payment.812", paymentDigest, List.of(
        new Charge("account.7", "INR-paise", 75_000),
        new Charge("beneficiary.9", "INR-paise", 75_000)));
Outcome result = ledger.reserve(payment);
```

1. A ₹750 payment reaches its home with ₹1,200 free on the account and
   ₹300 on the beneficiary. Only the ₹450 beneficiary deficit needs funding.
   A batch size of one limits each transfer to the exact deficit.
2. If the donor has ₹200 for that beneficiary, it refuses. Both balances
   remain unchanged. A second distinct ₹750 payment to the same beneficiary
   may be declined locally. A ₹250 payment still fits at home. A ₹400
   payment before that local spend would need only ₹100 and must probe.
3. On HELD, deduplicate execution using the payment ID. After confirmed
   execution call `ledger.commit(payment)`. Release only after establishing
   that the transfer cannot execute. For an unknown outcome reconcile with the
   payment system before finalization. Ledger retries alone cannot deduplicate
   a bank transfer.
4. A suppressed decline stays final for that ID. New capacity helps future
   attempts. Require separate business authorization before issuing a new
   payment ID. Disable suppression for flows requiring immediate reconsideration
   of each distinct payment.

## AI inference walkthrough

An inference dispatcher budgets tenant tokens, shared inference work and
spend together. Give any renewable allowance a separate authorized issuer.

```java
var limits = List.of(new Budget("tenant.tokens", "token", 1_000_000, RENEWABLE),
                     new Budget("gpu.work", "unit", 10_000, FIXED),
                     new Budget("tenant.bill", "INR-paise", 100_000, FIXED));
var job = new Intent("job.483", inferenceDigest, List.of(
        new Charge("tenant.tokens", "token", 4096),
        new Charge("gpu.work", "unit", 12),
        new Charge("tenant.bill", "INR-paise", 75)));
Outcome result = ledger.reserve(job);
```

1. Enforce the reserved maximum during execution. A job with a 1,024-token
   shortfall can trigger a pull. If the donor refuses, another equally short
   job may be skipped. A smaller job that fits locally still runs.
2. After one deduplicated execution, settle measured costs once.

```java
ledger.settle(job, List.of(new Usage("tenant.tokens", "token", 3100),
        new Usage("gpu.work", "unit", 8),
        new Usage("tenant.bill", "INR-paise", 54)));
```

3. Settlement restores 996 tokens, 4 work units and 21 paise to the home.
   A separate signed grant can replenish the renewable token budget through
   shard zero. Suppression never mints rights. A donor-side refund or grant
   may remain undiscovered until a probe. Use a shorter age or lower skip
   limit when that delay matters.

## Guarantees and limits

For K permitted skips and an age limit D, each uninterrupted run of N
identical serial misses against an exhausted peer makes exactly
`ceil(N / (K + 1))` calls if no age limit expires. Expiry, changing vectors,
retries, overlapping probes and restarts can increase calls. The expiry clock
starts at the original local probe. Suppression never extends the deadline.

After donor recovery, one old refusal can cost at most K further matching
fresh declines. At the first fresh miss at or after expiry a probe is due
unless an earlier probe superseded it. If arrivals are at most I apart,
a still-affordable fixed request is probed within D + I and can finish
within D + I + L when the complete call and local decision take at most L.
This assumes a stable route, sufficient stock throughout the probe, reliable
service and no competing spend. There is no background timer, no retry of a
final decline and no unconditional guarantee during partitions.

`formal/weighted/Suppression.lean` checks conservation under arbitrary
interleavings of accounting transitions and skips, refusal dominance,
late replies, the count and age bounds, and the exact serial call count.
These are abstract proofs relying on the storage, clock and message
assumptions of hybrid escrow. Run `bash formal/weighted/verify.sh` with
Lean 4.19.0. The deterministic recovery test holds donor stock for 257
identical misses and releases it just after the last refusal.

## Replay the comparison

```sh
for load in full half; do
  RATEBRAID_PRESSURE=$load ./gradlew :exposure:test --tests '*AdaptiveReplayTest' --rerun-tasks --console=plain > "$load.log"
done
python3 formal/weighted/pressure.py full.log half.log
```

The [eight workload profiles](WEIGHTED_ESCROW.md#online-replay) offer 400
jobs per trial at FIFO depth eight. Full uses budgets equal to measured
demand. Half halves each budget. Each mode has five timed trials per profile
and a warmup. `pull8` is ordinary hybrid and `pullQuiet` adds 15 skips and
25 ms. Delay adds 2 ms per peer call. `SKIP_CSV` counts suppression decisions,
`MISS_CSV` records calls and funding, and `PIPE_CSV` records spend and latency.
Inspect declines and successful p99 alongside all-attempt p99. These are
closed-loop integration tests using loopback PostgreSQL and separate local
SQLite WAL stores with in-process signed transfers.
