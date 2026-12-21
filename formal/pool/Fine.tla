------------------------------ MODULE Fine ------------------------------
EXTENDS Naturals, FiniteSets
CONSTANT Early, DropBank
P == 1..2
K == 1..3
Tag(k) == IF k = 3 THEN 2 ELSE 1
Ids == P \X K
H == 2
VARIABLES owner, tag, ttl, bank, debt
vars == <<owner,tag,ttl,bank,debt>>
Init == /\ owner = 0 /\ tag = 0 /\ ttl = 0
        /\ bank = [p \in P |-> 0] /\ debt = [id \in Ids |-> 0]
Dec(t) == IF t > 0 THEN t-1 ELSE 0
Tick(p) == /\ bank' = [bank EXCEPT ![p] = Dec(@)]
           /\ ttl' = IF owner = p THEN Dec(ttl) ELSE ttl
           /\ debt' = [i \in Ids |-> IF i[1] = p THEN Dec(debt[i]) ELSE debt[i]]
           /\ UNCHANGED <<owner,tag>>
FineHit(p,k) == owner = p /\ tag = Tag(k) /\ ttl > 0
Blocked(p,k) == FineHit(p,k) \/ (~DropBank /\ bank[p] > 0)
Grant(p,k) ==
    /\ ~Blocked(p,k)
    /\ debt' = [debt EXCEPT ![<<p,k>>] = H]
    /\ IF owner = 0 \/ (owner = p /\ ttl = 0)
       THEN /\ owner' = p /\ tag' = Tag(k) /\ ttl' = H /\ UNCHANGED bank
       ELSE /\ bank' = [bank EXCEPT ![p] = H] /\ UNCHANGED <<owner,tag,ttl>>
Sweep == /\ owner # 0 /\ (Early \/ ttl = 0)
         /\ owner' = 0 /\ ttl' = 0 /\ tag' = 0 /\ UNCHANGED <<bank,debt>>
Next == Sweep \/ (\E p \in P: Tick(p) \/ (\E k \in K: Grant(p,k)))
Conservation == \A i \in Ids: debt[i] > 0 => Blocked(i[1],i[2])
Isolation == \A p \in P: (\A k \in K: debt[<<p,k>>] = 0) => (\A k \in K: ~Blocked(p,k))
========================================================================
