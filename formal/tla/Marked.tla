------------------------------ MODULE Marked ------------------------------
EXTENDS Naturals, FiniteSets, Sequences
CONSTANT Fault
Keys == 1..4
Slots == 1..3
Extra == {2,3}
VARIABLES cells, live, marks, owed, batch, hint, unsafe
vars == <<cells, live, marks, owed, batch, hint, unsafe>>
Home(k) == k % 2
Phys(c) == {Home(c[i]) : i \in {j \in Extra : c[j] # 0}}
Retire(i) ==
    IF i \notin Extra \/ cells[i] = 0 THEN marks
    ELSE IF Fault # "lose" /\
            (\E j \in Extra \ {i} : cells[j] # 0 /\ Home(cells[j]) = Home(cells[i]))
         THEN marks ELSE marks \ {Home(cells[i])}
Found(k) == {i \in Slots : cells[i] = k /\ (i = 1 \/ Home(k) \in marks)}
Seen(k) == Found(k) \cap live # {}
Init == /\ cells = [i \in Slots |-> 0] /\ marks = {}
        /\ live = {} /\ owed = {} /\ batch = <<>> /\ hint = <<>> /\ unsafe = FALSE
Read(a,b) ==
    /\ batch = <<>> /\ batch' = <<a,b>> /\ hint' = <<Seen(a),Seen(b)>>
    /\ UNCHANGED <<cells,live,marks,owed,unsafe>>
Clear ==
    /\ batch # <<>> /\ batch' = <<>> /\ hint' = <<>>
    /\ UNCHANGED <<cells,live,marks,owed,unsafe>>
Expire(i) ==
    /\ i \in live
    /\ live' = live \ {i}
    /\ owed' = owed \ {cells[i]}
    /\ UNCHANGED <<cells,marks,batch,hint,unsafe>>
Rebase ==
    /\ cells' = [i \in Slots |-> IF i \in live THEN cells[i] ELSE 0]
    /\ marks' = IF Fault = "reset" THEN {} ELSE Phys(cells')
    /\ UNCHANGED <<live,owed,batch,hint,unsafe>>
Place(k,i) ==
    /\ cells' = [cells EXCEPT ![i] = k]
    /\ marks' = IF i \in Extra THEN Retire(i) \cup {Home(k)} ELSE marks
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
             /\ UNCHANGED <<cells,live,marks,owed,unsafe>>
          \/ /\ ~busy /\ \E i \in available : Place(k,i)
          \/ /\ ~busy /\ available = {} /\ Fault = "overwrite" /\ Place(k,1)
Next == (\E a,b \in Keys : Read(a,b)) \/ Clear \/ Serve \/ Rebase
        \/ (\E i \in Slots : Expire(i))
Spec == Init /\ [][Next]_vars
Conservation == ~unsafe
Exact == /\ marks = Phys(cells)
         /\ owed = {cells[i] : i \in live}
         /\ \A i,j \in Slots : (i # j /\ cells[i] # 0) => cells[i] # cells[j]
=============================================================================
