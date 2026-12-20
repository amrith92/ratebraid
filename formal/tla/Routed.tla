--------------------------- MODULE Routed ---------------------------
EXTENDS Naturals, FiniteSets
CONSTANT Fault
VARIABLES row, live, bits, owed, unsafe
vars == <<row, live, bits, owed, unsafe>>
\* One source, one home slot, two ordinary alternatives of two slots and one slot
\* and an exact reserve. Each route has two suffix buckets.
Keys == 1..6
Slots == 1..5
Alt == 2..4
Flag(i,k) == <<i \div 2, k % 2>>
Phys(r) == {Flag(i,r[i]) : i \in {j \in Alt : r[j] # 0}}
Seen(k) ==
    {i \in Slots : row[i] = k /\
      (i \notin Alt \/ (Flag(i,k) \in bits /\ ~(Fault = "early" /\ 1 \notin live)))}
Retire(i) ==
    IF i \notin Alt \/ row[i] = 0 THEN bits
    ELSE IF Fault = "sticky" \/ (Fault # "lose" /\
        (\E j \in Alt \ {i} : row[j] # 0 /\ Flag(j,row[j]) = Flag(i,row[i])))
      THEN bits ELSE bits \ {Flag(i,row[i])}
Init == /\ row = [i \in Slots |-> 0] /\ live = {} /\ bits = {}
        /\ owed = {} /\ unsafe = FALSE
Expire(i) ==
    /\ i \in live /\ live' = live \ {i} /\ owed' = owed \ {row[i]}
    /\ UNCHANGED <<bits,row,unsafe>>
Rebase ==
    /\ bits' = IF Fault = "reset" THEN {} ELSE bits
    /\ UNCHANGED <<row,live,unsafe,owed>>
Admit(k) ==
    LET free == Slots \ live
        candidates == IF Seen(k) # {} THEN Seen(k)
                      ELSE IF free = {} /\ Fault = "overwrite" THEN {1}
                      ELSE {i \in free : \A j \in free : i <= j}
    IN /\ Seen(k) \cap live = {}
       /\ \E i \in candidates :
           /\ row' = [row EXCEPT ![i] = k]
           /\ bits' = IF i \in Alt THEN Retire(i) \cup {Flag(i,k)} ELSE bits
           /\ live' = live \cup {i}
           /\ unsafe' = (unsafe \/ k \in owed \/ i \in live)
           /\ owed' = owed \cup {k}
Next == Rebase \/ (\E i \in Slots : Expire(i)) \/ (\E k \in Keys : Admit(k))
Spec == Init /\ [][Next]_vars
Conservation == ~unsafe /\ owed = {row[i] : i \in live}
Exact == /\ bits = Phys(row)
         /\ \A i,j \in Slots : (i # j /\ row[i] # 0) => row[i] # row[j]
======================================================================
