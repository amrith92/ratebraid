---------------------------- MODULE Deadline ----------------------------
EXTENDS Naturals, Sequences, FiniteSets
CONSTANT Fault
VARIABLES t, q, status
vars == <<t,q,status>>
\* Status by offered id. 1 pending, 2 source expiry, 3 full, 4 purged,
\* 5 drain expiry, 6 granted, 7 inventory refusal, 8 duplicate key.
Due(i) == i \div 2 + 2
Paid == {i \in DOMAIN status : status[i]=6}
Pending == {i \in DOMAIN status : status[i]=1}
Init == t=0 /\ q = <<>> /\ status = <<>>
Tick == /\ t<5 /\ t'=t+1 /\ UNCHANGED <<q,status>>
Offer ==
    LET id == Len(status)+1
        code == IF t>=Due(id) THEN 2 ELSE IF Len(q)=2 THEN 3 ELSE 1
    IN /\ id<=6 /\ t>=id \div 2
       /\ status'=Append(status,code)
       /\ q'=IF code=1 THEN Append(q,id) ELSE q
       /\ UNCHANGED t
Purge ==
    /\ Len(q)>0 /\ t>=Due(Head(q))
    /\ LET stale == {i \in Pending : t>=Due(i)}
       IN /\ q'=SelectSeq(q,LAMBDA i: i \notin stale)
          /\ status'=IF Fault="lose" THEN status ELSE
               [i \in DOMAIN status |-> IF i \in stale THEN 4 ELSE status[i]]
    /\ UNCHANGED t
Drain ==
    /\ q # <<>>
    /\ LET id == Head(q)
           repeat == \E j \in Paid : j%3=id%3
           code == IF t>=Due(id) THEN 5
                   ELSE IF Cardinality(Paid)>=2 /\ Fault#"overspend" THEN 7
                   ELSE IF repeat /\ Fault#"regrant" THEN 8 ELSE 6
       IN status'=[status EXCEPT ![id]=code]
    /\ q'=Tail(q) /\ UNCHANGED t
Done == t=5 /\ Len(status)=6 /\ q = <<>> /\ UNCHANGED vars
Next == Tick \/ Offer \/ Drain \/ Purge \/ Done
Spec == Init /\ [][Next]_vars
Conservation ==
    /\ Len(q)<=2 /\ {q[i]:i \in DOMAIN q}=Pending /\ Cardinality(Pending)=Len(q)
    /\ Cardinality(Paid)<=2 /\ Cardinality({i%3:i \in Paid})=Cardinality(Paid)
    /\ \A i,j \in DOMAIN q: i<j => q[i]<q[j]
=============================================================================
