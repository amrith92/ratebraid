------------------------------- MODULE Primary -------------------------------
EXTENDS Naturals, FiniteSets
CONSTANT Fault
VARIABLES home, spill, owed, count, pending, unsafe
vars == <<home, spill, owed, count, pending, unsafe>>
Keys == 1..5
Cap(n) == IF n > 3 THEN 3 ELSE n
Init == /\ home = 0 /\ spill = {} /\ owed = {}
        /\ count = 0 /\ pending = 0 /\ unsafe = FALSE

\* One lane of capacity one, one home slot, four possible spill
\* residents sharing a counter. Owed is the independent ghost ledger.
Offer(k) == /\ pending = 0 /\ pending' = k
            /\ UNCHANGED <<home, spill, owed, count, unsafe>>
Full == /\ pending # 0 /\ Fault = "full" /\ unsafe' = TRUE
        /\ UNCHANGED <<home, spill, owed, count, pending>>
Serve ==
    LET k == pending
        visible == k = home \/ ((count > 0 /\ Fault # "skip") /\ k \in spill)
    IN /\ pending # 0 /\ pending' = 0
       /\ IF visible
          THEN UNCHANGED <<home, spill, owed, count, unsafe>>
          ELSE /\ unsafe' = (unsafe \/ k \in owed)
               /\ owed' = owed \cup {k}
               /\ IF home = 0
                  THEN /\ home' = k /\ UNCHANGED <<spill, count>>
                  ELSE /\ count' = Cap(count+1)
                       /\ \/ /\ home' = home /\ spill' = spill \cup {k}
                          \/ /\ home' = k
                             /\ spill' = IF Fault = "move" THEN spill ELSE spill \cup {home}
Expire(k) == /\ k \in owed /\ owed' = owed \ {k}
             /\ UNCHANGED <<home, spill, count, pending, unsafe>>
Reclaim(k) == /\ k \notin owed /\ k \in spill \cup {home}
              /\ IF k = home
                 THEN /\ home' = 0 /\ UNCHANGED <<spill,count>>
                 ELSE /\ home' = home /\ spill' = spill \ {k}
                      /\ count' = IF count = 3 /\ Fault # "under"
                                  THEN Cap(Cardinality(spill \ {k}))
                                  ELSE IF count > 0 THEN count-1 ELSE 0
              /\ UNCHANGED <<owed,pending,unsafe>>
Next == Full \/ Serve \/ (\E k \in Keys : Offer(k) \/ Expire(k) \/ Reclaim(k))
Spec == Init /\ [][Next]_vars
Conservation == ~unsafe
Directory == /\ count = Cap(Cardinality(spill))
             /\ home \notin spill
             /\ owed \subseteq (spill \cup {home})
             /\ Cardinality(spill) <= 4
=============================================================================
