# Sharing unused refill between two gateways

Suppose each gateway has room for 50 permits and earns five between
arrivals. One spends two each time. Once its bucket is full again, three
of those five permits would be lost. The gateway can offer those three
to its peer while keeping its entire bucket and future refill.

The experimental [ContinuousEntitlement](https://github.com/amrith92/ratebraid/blob/main/core/src/main/java/io/ratebraid/core/adaptive/ContinuousEntitlement.java)
controller implements that rule with constant state. Unlike
[one-burst lending](REFILL_ENTITLEMENT.md), it never resets a balance at a
reporting boundary. A peer that drops every offer still retains the same
admission opportunities as an independent local bucket. Initial idle burst
capacity stays at home. Only new refill that overflows can move.

## Integration contract

Use two equal single-writer owners and a common nonnegative tick clock.
Each tick earns one credit per owner. For example, with milliseconds as
ticks and a cost of 200 ticks, each owner earns five permits per second.
The initial state is full. A new generation requires a coordinated fresh
budget or safe state handover. Reinitializing after a crash can double spend.
Use a unique fenced generation, identical plans and authenticated peers.
There is no persistence, clock agreement or transport in the class.

```java
var budget = new ContinuousEntitlement(generation, ownerId, 0L, 50, 200L);

// On each arrival, advance first. Keep checks and commit on one writer.
budget.advanceTo(nowMillis);
if (budget.hasPermit() && admitMerchantAndAccountAtomically(request)) {
    budget.commit();
    dispatch(request);
} else {
    reject(request);
}
```

Drive the reporting timer independently of arrivals, including idle periods.
At each common boundary advance both writers to that timestamp, process
queued offers for the last closed interval, then call
`settle(boundary)` locally before admissions at that time. Send the returned
offer only if its credit is positive. Each owner can progress without waiting
for the other. Always advance to delivery time before calling `accept`.
Buffer early messages until the matching interval is closed. Messages older
than the previous interval are unusable. Dropping an offer is safe.
A long reporting interval can waste surplus because each report is capped
at one local bucket.

## Why current free space is insufficient

An old offer could have been earned before the receiver filled its bucket
and emptied it again. Crediting it solely because there is room now could
allow another burst too soon. Each receiver remembers the least free space
in the previous and current intervals. It takes at most that much from
one matching offer, once. Acceptance also reduces the current interval's
record of free space, since the next offer can overlap the delivery delay.
A full receiver therefore rejects offers spanning that full instant.

## Bounds and assumptions

Let C be the local capacity in ticks and K the cost of a start. Both
owners must follow the serialized protocol and use identical reporting
boundaries. Consider the same ordered stream of eligible unit requests,
with other limits held fixed. Home credit pays first. Only if it cannot
pay can a whole extra permit be used. This leaves the home balance
identical to the private bucket after each event. For home balance H,
the next home permit takes max(0, K − H) idle ticks and full recovery
takes C − H. A private grant cannot be lost to a peer. No claim applies
to a different eligibility stream caused by shared downstream budgets.

For an arbitrary time interval of duration T, split any elapsed-time
update at the interval start. For one owner, let A be total initial
balance, W spending, D discarded home refill and I accepted incoming
credit. Then W + D ≤ A + T + I. Two facts bound incoming credit.

1. Receipts for source intervals beginning before the cut consume at
   most C − A. Only the last closed interval and the interval spanning
   the cut can still contribute. Free space cannot grow within the
   interval record. Any acceptance reduces that record before rotation.
2. Later receipts are covered by the peer's D, as source intervals are
   disjoint, offers are accepted once, and bonus credit is never reissued.

Summing cancels the discarded refill and bounds total starts by
floor((2C + 2T) / K). This gives the pooled token bucket's burst and
rate envelope even with delayed, missing or duplicate offers. It does
not guarantee pooled utilization.

[Symbolic induction checks](https://github.com/amrith92/ratebraid/blob/main/formal/refill/continuous.py)
cover the arithmetic, isolation, delay and interval lemmas in Z3 and
cvc5. The argument above composes the lemmas under the delivery contract.
Java tests separately cover overlapping offers, stale generations,
fractional balances and 50,000 irregular steps under faults. See the
[partial-refill replay](https://github.com/amrith92/ratebraid/blob/main/benchmarks/refill/README.md#partial-refills).
