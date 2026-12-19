----------------------------- MODULE Regional -----------------------------
EXTENDS Naturals, FiniteSets, TLC
CONSTANT Fault
Keys == 1..4
Slots == 1..5
Choices == 1..2
Choice(i) == IF i = 1 THEN 0 ELSE IF i <= 3 THEN 1 ELSE 2
Weight(i) == IF i = 1 THEN 0 ELSE IF i <= 3 THEN 1 ELSE 33
VARIABLES cells, owed, packed, view, unsafe
vars == <<cells, owed, packed, view, unsafe>>
Ref(bits,c) == IF c = 1 THEN bits % 33 ELSE bits \div 33
Real(c) == Cardinality({i \in Slots : Choice(i) = c /\ cells[i] # 0})
Visible(i,bits) == i = 1 \/ Ref(bits,Choice(i)) > 0
Found(k,bits) == \E i \in Slots : cells[i] = k /\ Visible(i,bits)
Free(i) == cells[i] \notin owed
Init == /\ cells = [i \in Slots |-> 0] /\ owed = {} /\ packed = 0
        /\ view = 0 /\ unsafe = FALSE
Warm == /\ view' = packed /\ UNCHANGED <<cells,owed,packed,unsafe>>
Spend(k,i) ==
   LET bits == IF Fault = "stale" THEN view ELSE packed IN
   /\ Free(i)
   /\ cells[i] = k \/ (~Found(k,bits) /\ (i = 1 \/ ~Free(1)))
   /\ cells' = [cells EXCEPT ![i] = k]
   /\ owed' = owed \cup {k}
   /\ unsafe' = (unsafe \/ k \in owed)
   /\ packed' = IF cells[i] # 0 THEN packed ELSE packed +
           (IF Fault = "wrong" /\ Choice(i) = 2 THEN 1 ELSE Weight(i))
   /\ UNCHANGED view
Expire(k) == /\ k \in owed /\ owed' = owed \ {k}
             /\ UNCHANGED <<cells,packed,view,unsafe>>
Remove(i) ==
   /\ cells[i] # 0 /\ Free(i)
   /\ cells' = [cells EXCEPT ![i] = 0]
   /\ packed' = IF Fault = "clear" /\ i # 1
                THEN packed-Weight(i)*Ref(packed,Choice(i))
                ELSE IF packed >= Weight(i) THEN packed-Weight(i) ELSE 0
   /\ UNCHANGED <<owed,view,unsafe>>
Next == Warm \/ (\E k \in Keys, i \in Slots : Spend(k,i))
        \/ (\E k \in Keys : Expire(k)) \/ (\E i \in Slots : Remove(i))
Spec == Init /\ [][Next]_vars
Directory == \A c \in Choices : Ref(packed,c) = Real(c)
Coverage == \A k \in owed : Found(k,packed)
Unique == \A k \in Keys : Cardinality({i \in Slots : cells[i] = k}) <= 1
Conservation == ~unsafe
=============================================================================
