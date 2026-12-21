---------------------------- MODULE Rotation ----------------------------
EXTENDS Naturals, FiniteSets
CONSTANT Early, SkipPrevious
K == 1..4
H == 3
Mask(k) == CASE k = 1 -> {1,2} [] k = 2 -> {2,3} [] k = 3 -> {1,3} [] OTHER -> {3,4}
Empty == [bits |-> {}, ttl |-> 0]
VARIABLES cur, prev, turn, debt
vars == <<cur, prev, turn, debt>>
Init == /\ cur = Empty /\ prev = Empty /\ turn = 0 /\ debt = [k \in K |-> 0]
Dec(x) == IF x > 0 THEN x-1 ELSE 0
Age(b) == [b EXCEPT !.ttl = Dec(@)]
Tick == /\ cur' = Age(cur) /\ prev' = Age(prev)
        /\ turn' = Dec(turn) /\ debt' = [k \in K |-> Dec(debt[k])]
Hit(b,k) == b.ttl > 0 /\ Mask(k) \subseteq b.bits
Covered(k) == Hit(cur,k) \/ (~SkipPrevious /\ Hit(prev,k))
Rotate == IF Early THEN TRUE ELSE (turn = 0 \/ cur.ttl = 0) /\ prev.ttl = 0
Spill(k) == /\ ~Covered(k)
            /\ debt' = [debt EXCEPT ![k] = H]
            /\ cur' = [bits |-> (IF Rotate THEN {} ELSE cur.bits) \cup Mask(k), ttl |-> H]
            /\ prev' = IF Rotate THEN cur ELSE prev
            /\ turn' = IF Rotate THEN H ELSE turn
Next == Tick \/ (\E k \in K: Spill(k))
Conservation == \A k \in K: debt[k] > 0 => Covered(k)
Order == /\ prev.ttl <= turn /\ turn <= cur.ttl
Drain == (\A k \in K: debt[k] = 0) => (\A k \in K: ~Covered(k))
========================================================================
