------------------------------ MODULE Routing ------------------------------
EXTENDS Naturals, FiniteSets, TLC
CONSTANT Mutation
Keys == 1..6
Homes == 1..2
Slots == 1..4
Deep == 3..4
Home(k) == IF k <= 3 THEN 1 ELSE 2
VARIABLES slot, refs, owed, unsafe
vars == <<slot,refs,owed,unsafe>>
Delta(i,k,h) == IF i \in Deep /\ k # 0 /\ Home(k) = h THEN 1 ELSE 0
Shown(k,i) == slot[i] = k /\ (i = Home(k) \/ refs[Home(k)] > 0)
Miss(k) == ~\E i \in Slots: Shown(k,i)
Reclaimable(i) == slot[i] = 0 \/ slot[i] \notin owed
Exact(h) == Cardinality({i \in Deep : Delta(i,slot[i],h) = 1})
Init == /\ slot = [i \in Slots |-> 0]
        /\ refs = [h \in Homes |-> 0]
        /\ owed = {}
        /\ unsafe = FALSE
Update(i,k) ==
    /\ slot' = [slot EXCEPT ![i] = k]
    /\ refs' = [h \in Homes |->
       LET loss == Delta(i,slot[i],h)
           gain == Delta(i,k,h)
           after == IF Mutation = "premature" /\ loss = 1 THEN 0
                    ELSE IF Mutation = "leak" THEN refs[h]
                    ELSE IF refs[h] >= loss THEN refs[h]-loss ELSE 0
       IN after + gain]
Spend(k,i) ==
    /\ Reclaimable(i)
    /\ Shown(k,i) \/ (Miss(k) /\ (i = Home(k) \/ (i \in Deep /\ ~Reclaimable(Home(k)))))
    /\ Update(i,k)
    /\ unsafe' = (unsafe \/ k \in owed)
    /\ owed' = owed \cup {k}
Expire(k) ==
    /\ k \in owed
    /\ owed' = owed \ {k}
    /\ UNCHANGED <<slot,refs,unsafe>>
Retire(i) ==
    /\ slot[i] # 0 /\ Reclaimable(i)
    /\ Update(i,0)
    /\ UNCHANGED <<owed,unsafe>>
Abort ==
    /\ refs' = IF Mutation = "abort" THEN [refs EXCEPT ![1] = @ + 1] ELSE refs
    /\ UNCHANGED <<slot,owed,unsafe>>
Reset ==
    /\ owed = {}
    /\ slot' = [i \in Slots |-> 0]
    /\ refs' = [h \in Homes |-> 0]
    /\ UNCHANGED <<owed,unsafe>>
Next == (\E k \in Keys,i \in Slots: Spend(k,i))
        \/ (\E k \in Keys: Expire(k)) \/ (\E i \in Slots: Retire(i))
        \/ Abort \/ Reset
Spec == Init /\ [][Next]_vars
Directory == \A h \in Homes: refs[h] = Exact(h)
Visible == \A k \in owed: \E i \in Slots: Shown(k,i)
Unique == \A k \in Keys: Cardinality({i \in Slots : slot[i] = k}) <= 1
Conservation == ~unsafe
=============================================================================
