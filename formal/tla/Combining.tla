----------------------- MODULE Combining -----------------------
EXTENDS Integers, FiniteSets
CONSTANTS CancelClaim, WrongClaim, Partial
\* One slot and two producers, including reuse by producer 1.
\* A helper's peek is advisory. Only the atomic exchange transfers ownership.
W == 1..3
VARIABLES pc, slot, peek, held, credit, grants, decisions, singles
vars == <<pc,slot,peek,held,credit,grants,decisions,singles>>
B == {"route","key"}
Init ==
    /\ pc = [i \in W |-> "new"] /\ slot = 0 /\ peek = 0 /\ held = 0
    /\ credit = [b \in B |-> 2] /\ decisions = [i \in W |-> 0]
    /\ grants = {} /\ singles = {}
Offer(i) ==
    /\ pc[i] = "new" /\ (i # 3 \/ pc[1] = "done")
    /\ slot' = IF slot = 0 THEN i ELSE slot
    /\ pc' = [pc EXCEPT ![i] = IF slot = 0 THEN "sent" ELSE "direct"]
    /\ UNCHANGED <<peek,held,credit,grants,decisions,singles>>
Withdraw(i) ==
    /\ pc[i] = "sent" /\ (slot = i \/ (CancelClaim /\ held = i))
    /\ slot' = IF slot = i THEN 0 ELSE slot
    /\ pc' = [pc EXCEPT ![i] = "direct"]
    /\ UNCHANGED <<peek,held,credit,grants,decisions,singles>>
Peek ==
    /\ peek = 0 /\ slot # 0 /\ held = 0 /\ peek' = slot
    /\ UNCHANGED <<pc,slot,held,credit,grants,decisions,singles>>
Exchange ==
    /\ peek # 0 /\ held = 0
    /\ held' = IF WrongClaim THEN peek ELSE slot
    /\ peek' = 0 /\ slot' = 0
    /\ UNCHANGED <<pc,credit,grants,decisions,singles>>
Busy ==
    /\ held # 0 /\ pc' = [pc EXCEPT ![held] = "direct"] /\ held' = 0
    /\ UNCHANGED <<slot,peek,credit,grants,decisions,singles>>
\* SharedPair models advancement and the separate physical stores under
\* both locks. Here a single joint step models that linearization point.
Decide(i) ==
    /\ (held = i \/ (held = 0 /\ peek = 0 /\ pc[i] = "direct"))
    /\ LET ok == \A b \in B : credit[b] > 0 IN
       /\ credit' = [b \in B |-> IF ok \/ (Partial /\ b = "route" /\ credit[b] > 0)
                                   THEN credit[b] - 1 ELSE credit[b]]
       /\ grants' = IF ok THEN grants \cup {i} ELSE grants
    /\ decisions' = [decisions EXCEPT ![i] = @ + 1]
    /\ pc' = [pc EXCEPT ![i] = "reply"] /\ held' = 0
    /\ UNCHANGED <<slot,peek,singles>>
Observe(i) ==
    /\ pc[i] = "reply" /\ pc' = [pc EXCEPT ![i] = "done"]
    /\ UNCHANGED <<slot,peek,held,credit,grants,decisions,singles>>
Single(b) ==
    /\ b \notin singles /\ credit[b] > 0 /\ (b = "key" \/ (held = 0 /\ peek = 0))
    /\ singles' = singles \cup {b} /\ credit' = [credit EXCEPT ![b] = @ - 1]
    /\ UNCHANGED <<slot,peek,held,pc,grants,decisions>>
Next == Peek \/ Exchange \/ Busy \/ (\E b \in B : Single(b))
    \/ (\E i \in W : Offer(i) \/ Withdraw(i) \/ Decide(i) \/ Observe(i))
    \/ ((\A i \in W : pc[i] = "done") /\ UNCHANGED vars)
Ownership ==
    /\ \A i \in W : (pc[i] = "sent") <=> (slot = i \/ held = i)
    /\ held = 0 \/ held # slot
    /\ \A i \in W : decisions[i] = IF pc[i] \in {"reply","done"} THEN 1 ELSE 0
Conservation == \A b \in B :
    credit[b] >= 0 /\ credit[b] + Cardinality(grants) + Cardinality({b} \cap singles) = 2
Spec == Init /\ [][Next]_vars
=================================================================
