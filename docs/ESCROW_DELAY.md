# Utilization under delayed escrow transfers

A shard admits only from its durable local balance. Delivery moves already
debited rights into the recipient's free balance. A decline is final. An
arbitrary burst can consume an entire pool before delivery, so even an
optimal split can guarantee zero against unrestricted request weights.

## Exact FIFO cover for joint costs

Consider one fresh burst at a home with balance vector b, after subtracting
any unrelated holds. Every request has the same positive reservation vector
M. Every grant settles at one of the feasible vectors A and B, each between
zero and M coordinatewise. At most H earlier grants are still live at each
decision. When a grant fills the FIFO to H+1, settle the oldest one. Drain
at the end. During a burst, denials do not drain the FIFO or change rights.
The proof indexes costs by grant order. For an end-to-end delay guarantee
the cost contract must hold across the delivery cut in that order.

To cover k grants, let l = min(k,H+1) and n = k-l. The kth decision must
cover l whole holds (including the new one) and n earlier settlements.
Every coordinate must fit simultaneously.

* With arbitrary repetition of A and B, use
  `N(k) = l M + n max(A,B)`, with coordinatewise maximum. This is exact
  even if the maximum vector itself is impossible. A single failing
  coordinate suffices to veto a grant. Repeating its expensive type
  witnesses failure.
* If each consecutive disjoint pair of grants contains one A and one B
  in either order, use
  `N(k) = l M + floor(n/2)(A+B) + (n mod 2) max(A,B)`.
  This saves exactly `floor(n/2) abs(A-B)` units on each coordinate.
  The odd tail can start with whichever type witnesses a deficient
  coordinate. No advance knowledge of its phase is necessary.

The guaranteed count K(b) is the largest k with N(k) ≤ b. With z
attempts before delivery, y after, and b' ≥ b after credit, k is guaranteed
exactly when all three checks hold.

1. k ≤ z + y
2. N(max(0,k-y)) ≤ b
3. N(k) ≤ b'

Equivalently, the guaranteed receiver count is
`min(K(b'), min(z,K(b)) + y)`. An immediate sender debit uses the
post-debit sender stock for its entire burst. Counts add across independently
chosen home traces. At fixed total T and at most E early receiver attempts,
the minimum over splits is
`min(T, K(sender after debit), K(b'), K(b) + max(0,T-E))`.
Concentrating all attempts at the worse endpoint attains it. A bound on
arrival rate and burst size gives E from the delay. Time alone gives no
finite arrival cap.

### What changes for settled usage

For the replay, M = (48,5,10), A = (40,2,8), B = (24,4,6) in tokens,
inference work and paise. Each home starts with (6400,600,1400). At
H = 7 the unrestricted threshold is 148 and the paired threshold is 194.
The 195th paired reservation can require 602 work units.

A count guarantee multiplied by the cheapest job can understate settled
usage. For any set of legal grant streams, inspect each prefix of length
n up to the offered count T. Keep a prefix if n = T or the next hold
would fail using that prefix's actual costs. The minimum accumulated
reward on those prefixes is exact. An unreachable blocking prefix may
have stopped earlier, which only reduces its nonnegative reward.
For T ≥ 158 the unrestricted minimum is 316 work units, compared with
148 × 2 = 296 from counting alone. If fewer than 158 fit, tokens and
paise cannot yet bind and the settled work must already exceed 560.
Repeating A grants exactly 158 and attains 316.

### Scope of the proof

[Joint.lean](../formal/weighted/Joint.lean) proves both cover formulas,
the exact saving, FIFO transition, two-cut equivalence, existence of a
counterexample whenever the test fails, the reward characterization and
the numerical thresholds. [Delay.lean](../formal/weighted/Delay.lean)
covers the scalar model and its minimum-shipment optimizer.
[Weighted.lean](../formal/weighted/Weighted.lean) covers conservation and
atomic vector transitions. Run each with Lean 4.19.0 and
`lean -DwarningAsError=true formal/weighted/Joint.lean`, changing the
filename for the other two. These are model proofs. No theorem assumes that
forecast traffic equals actual traffic or claims a globally optimal online
allocation. The Java integration, transport, scheduling and storage
implementation are tested separately.

## Using the policy

```java
var cover = new JointCover(1, 7,
    Map.of("tokens", 48L, "work", 5L, "bill", 10L),
    Map.of("tokens", 40L, "work", 2L, "bill", 8L),
    Map.of("tokens", 24L, "work", 4L, "bill", 6L),
    true);
var next = donor.redistributeJoint(ownSample, peerSample, signingKey, cover);
```

The last flag asserts the paired contract. Use false when types can
repeat. Catalog and grant ordering are application assumptions. The
controller checks the meter counts and peak holds, but does not enforce
the sequence. Use this controller for a book dedicated to one common
reservation shape. Missing coordinates, variable holds, releases, early
drains and different settlement schedules can change exact utilization.
Under a bad forecast, the ledger still enforces atomic local charges.

The controller reads past unique request counts, including declines. It
tries to cover the hot side through the delay plus one observation. If
both targets fit, it batches up to one extra hot window, splitting spare
capacity and protecting the reverse direction where feasible. Otherwise
it falls back to proportional placement with one retained hold.
It skips repeated reversals and waits one sample when aggregate arrivals
more than double. These are heuristics. A late change in any sampled
donor balance cancels the whole proposal inside the fenced transaction.
No extra coordination occurs during admission or settlement.
