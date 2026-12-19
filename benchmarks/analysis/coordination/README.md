# How much synchronization can an online controller avoid?

Keep adaptive-16. Two online policies were tested against the same grants, worker order and timestamps. Neither qualifies for production. The Java changes in this directory are applied only to an exported copy. The normal build has no new admission path or configuration switch.

## Results

All counts below include unsuccessful global attempts. Each run has a separate goodput target. The first two columns count offline episodes for the adaptive-16 legitimate target. The lower bound permits a different subset of legitimate offers. The feasible plan retains each actual legitimate admission. Both allow arbitrary ownership, know the future and omit abuse. They are reference points for mixed traffic, where the online policy sees all offers without labels.

| Trace family | Lower | Feasible | Adaptive-16 | Reset | Carry | Carry attempts without a switch | Carry traces losing legitimate service |
|---|---:|---:|---:|---:|---:|---:|---:|
| Integrated migration (210) | 2,234 | 2,467 | 22,096 | 36,037 | 29,948 | 13,988 | 0 |
| Standalone migration (210) | 2,592 | 2,880 | 48,845 | 64,280 | 57,188 | 25,918 | 0 |
| Contested shapes (78) | 117 | 210 | 59,585 | 72,212 | 59,747 | 56,718 | 2 |
| Regional escrow (72) | 376 | 710 | 2,732 | 18,036 | 6,754 | 2,728 | 4 |
| Rotation (4) | 79 | 83 | 2,147 | 1,989 | 1,699 | 985 | 0 |
| Serial placement (4) | 82 | 82 | 26,350 | 250,000 | 250,000 | 150,000 | 0 |

Both variants served 1,053,819 legitimate requests in each migration matrix. Carry lost 3 and 1 on the two INDISTINGUISHABLE runs (seeds 2501 and 17971). It also lost 18 on SPIKY region b and 1 on WEIBULL region a in each regional engine. Aggregate gains of 150 and 104 respectively mask these losses. The contested runs admitted 92 more abuse requests. Reset lost service in ten traces and failed the built-in regional SPIKY threshold in both engines. Its experiment patch defers scenario assertions until the suite ends and still returns failure. No unsafe admission was observed.

On 12 additional seeds with randomly changing owner and dwell, each serving 32,000 requests, adaptive-16 needed 2,454 attempts, reset 4,277 and carry 2,512. With two workers, 300/s, burst 80 and one owner receiving 200/s from empty, the counts were 2, 495 and 6. The fixed hot split serves that stream without transfers. Reset repeatedly forgets sustained demand.

The ten-request rotation is especially informative. Of 8,000 calls, adaptive-16 coordinated 1,604 times and carry 808 times. **All 808 were credit movements with zero ownership switches.** One offline event suffices. Even the best rotation improvement (49.6%) missed the 50% gate. At dwell 50, 500 and 2,000, carry needed 803, 68 and 20 attempts against 485, 47 and 11. The next experiment should isolate the distribution of existing credit after a transfer while holding future refill shares fixed. Count denied attempts separately and keep the per-trace gates.

### Latency

OpenJDK 21, JMH 1.37 sample time, one fork per arm in each of two opposite orders, two 500 ms warmups and three 600 ms measurements. One-thread tests use four logical workers. Both arms use the same experimental binary with the policy selected at JVM startup. These are exploratory shared-host results. Some replay work overlapped timing. Run on isolated cores before drawing a latency conclusion.

| p99 ns | Adaptive-16 first pair | Carry first pair | Adaptive-16 second pair | Carry second pair |
|---|---:|---:|---:|---:|
| Rotation 10 | 661 | 321 | 652 | 571 |
| Rotation 50 | 652 | 692 | 681 | 711 |
| Rotation 500 | 601 | 381 | 661 | 701 |
| Rotation 2,000 | 301 | 331 | 331 | 360 |
| Integrated, one thread | 341 | 511 | 401 | 370 |
| Integrated, four threads | 251 | 531 | 722 | 281 |
| Mixed, four threads | 451 | 782 | 842 | 552 |

The 20% rapid migration reduction, 30% contention reduction and 5% maximum uncontended overhead were not reproducible across orders. Reject on work and service even if timing improves.

## Scope of the proof

One event may pool all workers, pay the trigger and repartition remaining balances, rates and caps. Any scheduled ownership change or reserve access costs an event. Between events, each worker uses private capped refill. Grants start empty with a free initial assignment. Order, routing, deadlines and worker identities are fixed. A denial can incur coordination. An event is distinct from the cost of acquiring locks or touching cells.

The restricted menu contains balanced shares and one hot alternative per worker. With n workers, cold refill is floor(R/(8n)) and cold cap is min(floor(B/n), max(one permit, floor(B/(8n)))). The selected worker takes the remainder. The existing coordinator checks every required budget before committing, charges once, redistributes cap overflow and prefetches up to 16 permits. Fractional remainders can be discarded on changes. Both policies retain the all-worker slow path.

Carry independently replays each worker from full at the current split. It latches an impossible debit until the split changes. Reset restarts that evidence after each credit-only shortage. A balanced failure at worker w rules out every split except hot(w), because every other split gives w at most the balanced rate and cap. A subsequent failure under hot(w) rules that out too. Each disjoint pair therefore requires at least one comparator event or one omitted accepted request. A comparator serving the same requests can be charged at most once per budget per event.

For b fixed physical budgets, O comparator events in this menu, L omitted services, U attempts without any certified switch and C total attempts, the bound is

    switches per budget ≤ 2(O + L) + 1
    C ≤ U + b(2(O + L) + 1)

The comparator here covers all accepted charges, including abuse. U can grow with the horizon. The theorem gives no constant factor for total attempts against the unrestricted offline planner. The evaluator independently scans accepted charges from full, discarding a segment only once every menu alternative fails. For a single budget, earliest such cuts give the maximum packing by earliest finish. The sum of per-budget switch limits checks recorded switches. Never sum simultaneous per-budget costs as a global lower bound.

For unrestricted rational shares, even an additive constant cannot rescue a deterministic constant-factor guarantee. Consider two workers, refill 1/s, burst 8, full legitimate service and rates fixed while silent. Start with feasible interval [1/4,2/4]. From [l/d,(l+1)/d], set n=32d. After 16 idle seconds, inspect worker A's current share. If n times that share is at most 32l+16 choose k=32l+31, otherwise choose k=32l. In n one-second slots send to A whenever floor(jk/n) increases and to B otherwise. One worker needs at least 15 permits beyond its silent refill, even allowing the whole eight-permit burst. Keep [k/n,(k+1)/n]. Every phase forces a paid event.

A single static split at either final endpoint works for all phases, with burst four each. The idle gap fills both. In final denominator units N, the empty space after each charge is bounded by 2N minus the scaled floor remainder on A and by N plus that remainder plus elapsed slots times the scaled interval width on B. Both stay below 4N. Thus offline pays zero for arbitrarily many phases. The construction uses an adaptive choice against a deterministic policy and exponentially increasing precision and horizon. It gives no such impossibility result for a fixed Java precision or randomized policies.

[Lean](../../../formal/lean/Synchronization.lean) checks silent-window bounds, packing, carried conservation, the one-event rotation, menu exclusion, conditional charging, nested adversarial choices and the offline inductive step. The trace-to-model correspondence, disjointness and accounting premises are explicit. Neither the JVM nor the optimizer is formally refined to Lean.

## Reproduce

Use JDK 21, Bash, Python 3 with NumPy, GNU C++17 and GMP on 64-bit Linux. Set DEPS to the absolute colon-separated classpath of the jars listed in java-deps.txt. Run from a committed checkout. The scripts export HEAD to fresh directories under the chosen output path. Keep Python assertions enabled.

    here=benchmarks/analysis/coordination
    out=$(mktemp -d)
    python3 "$here/adversary.py"
    bash "$here/run.sh" base "$out"
    TIMING=1 bash "$here/run.sh" carry "$out"
    python3 "$here/latency.py" "$out/carry/final"
    bash "$here/run.sh" reset "$out"

The last command is a negative control and should exit nonzero with the two SPIKY failures. The new/hold, traffic and extra directories contain logical traces. The mode column describes the harness, the enclosing directory selects the controller. The optional trace sink is for serial logical replays only. The binary header contains big-endian int32 worker count, period in ms and budget count, then three pairs of int64 cap and refill in nano-permits and nano-permits/s. Each record has int32 milliseconds, uint8 worker, uint8 flags. Low bits indicate protected, legitimate, admitted, coordinated. The high nibble counts switches in candidate builds.

The base run generates lower witnesses and feasible schedules, replays them independently and checks six corruptions. In bounds.csv, count is the count-preserving lower bound, fixed the stronger fixed-subset bound and feasible the cost of an explicit schedule. The solver permits a nano-permit of rounding slack per cell only on the lower side. In comparison.csv the residual column is U. The tests use synthetic data only. To audit the proofs, run lake build --wfail in formal/lean and the axiom checks from the formal verification workflow.
