------------------------------- MODULE Packed -------------------------------
EXTENDS Naturals, TLC
CONSTANT Mutation
\* Two identities share a single location. One permit is four subunits.
\* Grid spacing two. One unit of grace, burst two, maximum idle drain ten.
Keys == 1..2
U == 4
Cap == 8
Drain == 10
VARIABLES owner, stored, actual, count, grace, phase, idle
vars == <<owner, stored, actual, count, grace, phase, idle>>
Dec(x) == IF x = 0 THEN 0 ELSE x-1
Init == /\ owner = 0 /\ stored = 0 /\ actual = [k \in Keys |-> 0]
        /\ count = 0 /\ grace = 0 /\ phase = 0 /\ idle = 0
Tick ==
    /\ stored' = Dec(stored)
    /\ actual' = [k \in Keys |-> Dec(actual[k])]
    /\ grace' = IF stored = 0 /\ Mutation # "sticky" THEN Dec(grace) ELSE grace
    /\ phase' = 1 - phase
    /\ idle' = IF idle = Drain THEN Drain ELSE idle+1
    /\ UNCHANGED <<owner,count>>
Open == stored = 0 /\ grace = 0
Spend(k) ==
    /\ owner = k \/ Open \/ Mutation = "replace"
    /\ stored = 0 \/ count < 2 \/ stored+U <= Cap
    /\ owner' = k
    /\ actual' = [actual EXCEPT ![k] = @ + U]
    /\ count' = IF Mutation = "forget" \/ stored = 0 THEN 1 ELSE 2
    /\ stored' = IF stored = 0 THEN
                     IF Mutation = "down" THEN U-phase ELSE U+phase
                 ELSE stored+U
    \* An arbitrary history hint may reserve a fully repaid location.
    /\ grace' \in (IF stored = 0 THEN {0, 1} ELSE {0})
    /\ idle' = 0 /\ UNCHANGED phase
Next == Tick \/ (\E k \in Keys : Spend(k))
Spec == Init /\ [][Next]_vars
Safety == /\ \A k \in Keys : actual[k] <= Cap /\ actual[k] <= (IF k=owner THEN stored ELSE 0)
          /\ owner = 0 \/ stored <= actual[owner] + 1
Recovery == idle = Drain => Open
=============================================================================
