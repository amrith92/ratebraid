------------------------ MODULE IncrementalPair ------------------------
EXTENDS Integers, FiniteSets
\* Two callers share one worker slot and each has a keyed stripe. Single
\* calls can spend a key in the gap before reclaim. Both guards hide the
\* separate route and account writes. Incremental.tla covers donor drains.
CONSTANTS EarlyRelease, StaleProbe, DoubleRefund
W == 1..2
VARIABLES pc, owner, local, donor, held, keys, singles, grants, refill, peerSpent
vars == <<pc, owner, local, donor, held, keys, singles, grants, refill, peerSpent>>
Init ==
    /\ pc = [i \in W |-> "start"] /\ owner = 0
    /\ local = 1 /\ donor = 1 /\ held = 0 /\ refill = 0 /\ peerSpent = 0
    /\ keys = [i \in W |-> 1] /\ singles = {} /\ grants = {}

\* Key acquisition always precedes the slot. The slow path takes a fresh key lock.
LockKey(i) ==
    /\ pc[i] \in {"start", "gap"}
    /\ pc' = [pc EXCEPT ![i] = IF @ = "start" THEN "fast" ELSE "slow"]
    /\ UNCHANGED <<owner, local, donor, held, keys, singles, grants, refill, peerSpent>>
Enter(i) ==
    /\ pc[i] \in {"fast", "slow"} /\ owner = 0
    /\ owner' = i
    /\ pc' = [pc EXCEPT ![i] = IF @ = "fast" THEN "local" ELSE "global"]
    /\ UNCHANGED <<local, donor, held, keys, singles, grants, refill, peerSpent>>
LocalMiss(i) ==
    /\ pc[i] = "local" /\ local = 0 /\ keys[i] > 0
    /\ pc' = [pc EXCEPT ![i] = "gap"] /\ owner' = 0
    /\ UNCHANGED <<local, donor, held, keys, singles, grants, refill, peerSpent>>
Reserve(i) ==
    /\ pc[i] = "global"
    /\ held' = IF local = 0 THEN donor ELSE 0
    /\ donor' = donor - held'
    /\ pc' = [pc EXCEPT ![i] = "prepared"]
    /\ UNCHANGED <<owner, local, keys, singles, grants, refill, peerSpent>>
Decide(i) ==
    /\ pc[i] \in {"local","prepared"}
    /\ pc[i] = "prepared" \/ local > 0 \/ keys[i] = 0
    /\ IF local + held > 0 /\ (keys[i] > 0 \/ (StaleProbe /\ pc[i] = "prepared"))
       THEN /\ local' = local + held - 1
            /\ donor' = donor + (IF DoubleRefund THEN held ELSE 0)
            /\ pc' = [pc EXCEPT ![i] = "writing"]
            /\ owner' = IF EarlyRelease THEN 0 ELSE i
       ELSE /\ donor' = donor + held /\ local' = local
            /\ pc' = [pc EXCEPT ![i] = "denied"] /\ owner' = 0
    /\ held' = 0
    /\ UNCHANGED <<keys, singles, grants, refill, peerSpent>>
CommitKey(i) ==
    /\ pc[i] = "writing" /\ keys' = [keys EXCEPT ![i] = @ - 1]
    /\ pc' = [pc EXCEPT ![i] = "allowed"] /\ grants' = grants \cup {i}
    /\ owner' = 0
    /\ UNCHANGED <<local, donor, held, singles, refill, peerSpent>>
Single(i) ==
    /\ pc[i] \in {"start","gap","denied","allowed"} /\ keys[i] > 0
    /\ keys' = [keys EXCEPT ![i] = @ - 1] /\ singles' = singles \cup {i}
    /\ UNCHANGED <<pc, owner, local, donor, held, grants, refill, peerSpent>>
Refill ==
    /\ owner = 0 /\ local = 0 /\ refill = 0 /\ local' = 1 /\ refill' = 1
    /\ UNCHANGED <<pc, owner, donor, held, keys, singles, grants, peerSpent>>
Peer ==
    /\ donor > 0 /\ donor' = donor - 1 /\ peerSpent' = peerSpent + 1
    /\ UNCHANGED <<pc, owner, local, held, keys, singles, grants, refill>>
Done == \A i \in W : pc[i] \in {"allowed","denied"}
Next == (\E i \in W : LockKey(i) \/ Enter(i) \/ LocalMiss(i) \/ Reserve(i)
         \/ Decide(i) \/ CommitKey(i) \/ Single(i)) \/ Refill \/ Peer \/ (Done /\ UNCHANGED vars)
Spec == Init /\ [][Next]_vars
Writing == {i \in W : pc[i] = "writing"}
Atomic ==
    /\ \A i \in Writing : owner = i /\ keys[i] = 1
    /\ grants = {i \in W : pc[i] = "allowed"}
    /\ grants \cap singles = {}
    /\ \A i \in W : keys[i] = (IF i \in (grants \cup singles) THEN 0 ELSE 1)
Conservation ==
    /\ local + donor + held + Cardinality(grants) + Cardinality(Writing) + peerSpent = 2 + refill
    /\ local \in 0..1 /\ donor + held \in 0..1
=============================================================================
