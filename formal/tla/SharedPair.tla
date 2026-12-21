------------------------ MODULE SharedPair ------------------------
EXTENDS Integers, FiniteSets
CONSTANTS UnlockEarly, StaleEpoch, ChargeDenied
\* Static integral unit refill, cap 2. Opposite arrival and lock orders
\* can force a common timestamp later than the caller's sampled time.
W == 1..3
B == {"route","account"}
Sample(i) == i - 1
VARIABLES pc, owner, clock, epoch, credit, earned, issued, singles
vars == <<pc, owner, clock, epoch, credit, earned, issued, singles>>
Init ==
    /\ pc = [i \in W |-> "start"] /\ owner = 0
    /\ clock = [b \in B |-> 0] /\ epoch = clock
    /\ credit = [b \in B |-> 1] /\ earned = clock
    /\ issued = {} /\ singles = {}
Max(x,y) == IF x > y THEN x ELSE y
Step(b,t) == IF credit[b] + t - clock[b] > 2 THEN 2 ELSE credit[b] + t - clock[b]
\* Acquisition retries spend nothing and stutter. Advance under both locks.
Acquire(i) ==
    /\ pc[i] = "start" /\ owner = 0 /\ owner' = i
    /\ pc' = [pc EXCEPT ![i] = "ready"]
    /\ LET t == Max(Sample(i),Max(clock["route"],clock["account"]))
           e == IF StaleEpoch \/ t = Sample(i) THEN Sample(i) \div 2 ELSE t \div 2
       IN /\ clock' = [b \in B |-> t]
          /\ epoch' = [b \in B |-> IF t > clock[b] THEN e ELSE epoch[b]]
          /\ credit' = [b \in B |-> Step(b,t)]
          /\ earned' = [b \in B |-> earned[b] + credit'[b] - credit[b]]
    /\ UNCHANGED <<issued,singles>>
Decide(i) ==
    /\ owner = i /\ pc[i] = "ready"
    /\ LET ok == \A b \in B : credit[b] > 0
       IN /\ pc' = [pc EXCEPT ![i] = IF ok THEN "write" ELSE "no"]
          /\ issued' = IF ok THEN issued \cup {i} ELSE issued
          /\ owner' = IF ok /\ ~UnlockEarly THEN i ELSE 0
          /\ credit' = IF ok \/ (ChargeDenied /\ credit["route"] > 0)
                       THEN [credit EXCEPT !["route"] = @-1] ELSE credit
    /\ UNCHANGED <<clock,epoch,earned,singles>>
Commit(i) ==
    /\ pc[i] = "write" /\ owner = i
    /\ pc' = [pc EXCEPT ![i] = "yes"] /\ owner' = 0
    /\ credit' = [credit EXCEPT !["account"] = @-1]
    /\ UNCHANGED <<clock,epoch,earned,issued,singles>>
Single(b,t) ==
    /\ owner = 0 /\ b \notin singles /\ t >= clock[b] /\ Step(b,t) > 0
    /\ clock' = [clock EXCEPT ![b] = t] /\ epoch' = [epoch EXCEPT ![b] = t \div 2]
    /\ credit' = [credit EXCEPT ![b] = Step(b,t)-1]
    /\ earned' = [earned EXCEPT ![b] = @ + Step(b,t) - credit[b]]
    /\ singles' = singles \cup {b} /\ UNCHANGED <<issued,pc,owner>>
Next == (\E i \in W : Acquire(i) \/ Decide(i) \/ Commit(i))
    \/ (\E b \in B, t \in 0..2 : Single(b,t))
    \/ ((\A i \in W : pc[i] \in {"yes","no"}) /\ UNCHANGED vars)
Atomic ==
    /\ issued = {i \in W : pc[i] \in {"write","yes"}}
    /\ \A i \in W : pc[i] = "write" => owner = i
CurrentEpoch == \A b \in B : epoch[b] = clock[b] \div 2
Conservation == \A b \in B :
    LET due == IF b = "account" THEN Cardinality({i \in W : pc[i] = "write"}) ELSE 0
        visible == credit[b] - due IN
    /\ visible \in 0..2 /\ earned[b] <= clock[b]
    /\ visible + Cardinality(issued) + Cardinality(singles \cap {b}) = 1 + earned[b]
Spec == Init /\ [][Next]_vars
====================================================================
