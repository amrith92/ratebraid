-------------------------- MODULE Staged --------------------------
EXTENDS Naturals, FiniteSets
CONSTANT Early, Partial, Stale
W == 1..2
K == 1..2
VARIABLES phase, key, root, actual, ideal, accepted, intact
vars == <<phase,key,root,actual,ideal,accepted,intact>>
Held(k) == {w \in W : key[w] = k /\ (phase[w] = 1 \/ (phase[w] = 2 /\ ~Early))}
Pending(k) == {w \in W : key[w] = k /\ phase[w] = 2}
Init == /\ phase = [w \in W |-> 0] /\ key = [w \in W |-> 1]
        /\ root = 2 /\ actual = [k \in K |-> 1] /\ ideal = actual
        /\ accepted = 0 /\ intact = TRUE
Prepare(w,k) ==
    /\ phase[w] = 0 /\ Held(k) = {}
    /\ phase' = [phase EXCEPT ![w] = 1] /\ key' = [key EXCEPT ![w] = k]
    /\ UNCHANGED <<root,actual,ideal,accepted,intact>>
Decide(w) ==
    LET k == key[w]
        ok == (root > 0 \/ Stale) /\ actual[k] > 0
    IN /\ phase[w] = 1
       /\ phase' = [phase EXCEPT ![w] = IF ok THEN 2 ELSE 0]
       /\ root' = IF ok \/ (Partial /\ root > 0) THEN root - 1 ELSE root
       /\ ideal' = IF ok THEN [ideal EXCEPT ![k] = @ - 1] ELSE ideal
       /\ accepted' = IF ok THEN accepted + 1 ELSE accepted
       /\ intact' = (ok \/ (root' = root /\ ideal' = ideal))
       /\ UNCHANGED <<key,actual>>
Publish(w) ==
    /\ phase[w] = 2
    /\ actual' = [actual EXCEPT ![key[w]] = @ - 1]
    /\ phase' = [phase EXCEPT ![w] = 0]
    /\ UNCHANGED <<key,root,ideal,accepted,intact>>
Refill(k) ==
    /\ Held(k) = {} /\ actual[k] = 0
    /\ actual' = [actual EXCEPT ![k] = 1] /\ ideal' = [ideal EXCEPT ![k] = 1]
    /\ UNCHANGED <<phase,key,root,accepted,intact>>
Observe == UNCHANGED vars
Next == Observe \/ (\E k \in K: Refill(k)) \/
        (\E w \in W: Decide(w) \/ Publish(w) \/ (\E k \in K: Prepare(w,k)))
Atomicity == intact
Conservation == /\ root \in 0..2 /\ root + accepted = 2
                /\ \A k \in K: ideal[k] \in 0..1 /\ actual[k] = ideal[k] + Cardinality(Pending(k))
Visible == \A k \in K: Held(k) = {} => actual[k] = ideal[k]
=================================================================
