------------------------------ MODULE Fixed ------------------------------
EXTENDS Naturals, FiniteSets, Sequences
CONSTANT Fault
Keys == 1..4
Slots == 1..3
Extra == {2,3}
VARIABLES cells, live, count, owed, batch, hint, unsafe
vars == <<cells, live, count, owed, batch, hint, unsafe>>
Phys(c) == Cardinality({i \in Extra : c[i] # 0})
Found(k) == {i \in Slots : cells[i] = k /\ (i = 1 \/ count > 0)}
Seen(k) == Found(k) \cap live # {}
Init == /\ cells = [i \in Slots |-> 0] /\ count = 0
        /\ live = {} /\ owed = {} /\ batch = <<>> /\ hint = <<>> /\ unsafe = FALSE
Read(a,b) ==
    /\ batch = <<>> /\ batch' = <<a,b>> /\ hint' = <<Seen(a),Seen(b)>>
    /\ UNCHANGED <<cells,live,count,owed,unsafe>>
Clear ==
    /\ batch # <<>> /\ batch' = <<>> /\ hint' = <<>>
    /\ UNCHANGED <<cells,live,count,owed,unsafe>>
Expire(i) ==
    /\ i \in live
    /\ live' = live \ {i}
    /\ owed' = owed \ {cells[i]}
    /\ UNCHANGED <<cells,count,batch,hint,unsafe>>
Rebase ==
    /\ cells' = [i \in Slots |-> IF i \in live THEN cells[i] ELSE 0]
    /\ count' = IF Fault = "reset" THEN 0 ELSE Phys(cells')
    /\ UNCHANGED <<live,owed,batch,hint,unsafe>>
Place(k,i) ==
    /\ cells' = [cells EXCEPT ![i] = k]
    /\ count' = IF Fault = "lose" /\ i \in Extra /\ cells[i] # 0 /\ cells[i] # k
                THEN 0 ELSE Phys(cells')
    /\ live' = live \cup {i}
    /\ owed' = owed \cup {k}
    /\ unsafe' = (unsafe \/ k \in owed \/ i \in live)
Serve ==
    /\ batch # <<>>
    /\ batch' = Tail(batch) /\ hint' = Tail(hint)
    /\ LET k == Head(batch)
           busy == IF Fault = "stale" THEN Head(hint) ELSE Seen(k)
           available == IF Found(k) # {} THEN Found(k) ELSE Slots \ live
       IN \/ /\ busy \/ available = {}
             /\ UNCHANGED <<cells,live,count,owed,unsafe>>
          \/ /\ ~busy /\ \E i \in available : Place(k,i)
          \/ /\ ~busy /\ available = {} /\ Fault = "overwrite" /\ Place(k,1)
Next == (\E a,b \in Keys : Read(a,b)) \/ Clear \/ Serve \/ Rebase
        \/ (\E i \in Slots : Expire(i))
Spec == Init /\ [][Next]_vars
Conservation == ~unsafe
Exact == /\ count = Phys(cells)
         /\ owed = {cells[i] : i \in live}
         /\ \A i,j \in Slots : (i # j /\ cells[i] # 0) => cells[i] # cells[j]
=============================================================================
