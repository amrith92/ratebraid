# Reclaiming service entitlements at the next full refill

Suppose two gateways each own 50 starts per burst. One has 20 eligible
requests and lends 30 permits. Its peer has 180 requests and spends all 80.
When the first gateway needs 50 in the next burst, waiting for idle capacity
at the borrower can leave it stuck at 20 indefinitely.

[RefillEntitlement](https://github.com/amrith92/ratebraid/blob/003ed020828484eca72bb1978f3b2e9126d226b9/core/src/main/java/io/ratebraid/core/adaptive/RefillEntitlement.java)
lets an owner lend surplus **only for the current burst**. Each full refill
restores the original split, even if the borrower is saturated or the
transport loses every message. To continue borrowing, the peer needs a fresh
grant. This deliberately costs more messages on sustained skew.

## When to use it

Choose this experimental, source-only controller when each of two
gateways needs its own share back at the next full refill. The
[measured trade-off](BENCHMARKS.md#gateway-entitlements) is more frequent
coordination and occasional unused capacity when a loan arrives late.
If your service spends continuously between refills, this controller's
reset rule would grant too much credit. Keep fixed shares or evaluate
[sharing only clipped refill](CONTINUOUS_ENTITLEMENT.md) on a common clock.

## Contract

Use the experimental controller with two single writers, equal entitlements,
unit costs, and a common logical grid on which the entire service bucket
refills between bursts. The replay uses 61 logical seconds, a burst of 100,
and 1,666,666,666 nano-permits per second. There can be no additional service
spending between bursts. Both owners must finish a burst before advancing.
A deployment needs a trusted clock or coordinator to enforce these boundaries.
Advancing the logical tick just because a queue drained would mint permits.

Each budget needs its own generation, with the same base, floor, and period
on both owners. Authenticate the peer and its messages. The controller
validates generation, sender, exact tick, amount and single use. It assumes
the sender actually debited the specified loan. The transport must fence
old writers and prevent generation reuse. Restart only with a newly fenced
generation at a coordinated full refill. There is no crash persistence.

The following sketch runs on the gateway's single admission thread. Apply
the same rule at both gateways. The leaf check must atomically commit both
merchant and account, or leave both unchanged. No callbacks may interleave
the successful check and service commit.

```java
var service = new RefillEntitlement(generation, ownerId, 50, 10, 61);
for (long tick : synchronizedFullRefills) {
    service.openBurst(tick);
    boolean tried = false;
    for (var request : batchFor(tick)) {
        if (!service.hasPermit() && !tried) {
            tried = true;
            receiveCurrentLoanOnce(tick).ifPresent(service::accept);
        }
        if (service.hasPermit() && admitBothLeaves(request)) {
            service.commit();
            dispatch(request);
        } else {
            reject(request);
        }
    }
    sendToPeer(service.closeBurst());
}
```

Close only after processing all eligible local work for the burst. Closing
seals spending before the loan becomes visible. With a base B, floor F and
local grants s, the loan is max(0, B − max(F, s)). A floor of 10 keeps at
least 10 at home, even if fewer were used. The receiving owner can install
one positive loan only after spending B. Neither owner can lend imported
permits again. A stale loan can never become usable in a later burst.

The benchmark adapter allows a single 250 µs poll on depletion. It publishes
a zero-amount status on transition to exhaustion and suppresses parking
when both peers were busy. The wait can overrun if the JVM is descheduled.
Hints affect utilization only. No timeout creates a local right.

## Bounds

For each owner let d count offers that would pass its independent leaf
limits and s count starts. Each owner serves at least min(d, B), assuming
it processes its entire queue and commits each eligible request while a
permit is available. This lower bound holds independently of delivery.
It applies to gateways, without promising an ordering among their tenants.

For exports x and y and imports i and j, outstanding rights total
(x − j) + (y − i). Add the two local balances B + i − s − x and
B + j − t − y, plus starts s + t, to obtain 2B. All terms are nonnegative.
Outstanding or unusable residual rights expire at the full refill.
The new allowance comes only from that refill. With B = 50 the envelope
is 100 starts per burst and at most 100k over k consecutive full bursts.

After a demand increase at a burst boundary, **zero additional bursts**
are required to recover the home share. A change after sealing must wait
until the next full refill. There is no corresponding guarantee for the
borrower's excess. For hot demand h ≥ B and cold demand c ≤ B, a timely
loan before the first unmet eligible offer yields

    c + min(h, B + B − max(F, c))

This equals pooled utilization if c ≥ F. Below F the loss is at most F − c.
With no usable grant the shortfall is min(h − B, B − c). With two saturated
owners each serves B. These bounds concern admission counts, not time to
process a queue.

[Symbolic checks](https://github.com/amrith92/ratebraid/blob/003ed020828484eca72bb1978f3b2e9126d226b9/formal/refill/verify.py) prove initialization, induction
over eligible offers, sealing, transfer installation and reset, plus recovery
and isolation lemmas. Ineligible offers, loss and discarded frames stutter.
Each premise has a Z3 witness. Both Z3 and cvc5 check the negated claims.
The result is a transition-system proof under the contract above. Java
behavior is tested separately. See the [replay and measured trade-offs](https://github.com/amrith92/ratebraid/blob/003ed020828484eca72bb1978f3b2e9126d226b9/benchmarks/refill/README.md).
