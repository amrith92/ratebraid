--------------------------- MODULE Locality ---------------------------
EXTENDS Naturals, TLC
CONSTANT Fault
Sub(x,y) == IF x < y THEN 0 ELSE x-y
Slots == 1..2
Keys == 1..3
Cost == 3
VARIABLES now, base, occupant, rel, head, cache, owed, over
vars == <<now,base,occupant,rel,head,cache,owed,over>>
Init == /\ now = 0 /\ base = 0
        /\ occupant = [i \in Slots |-> 0] /\ rel = [i \in Slots |-> 0]
        /\ head = 1 /\ cache = 0
        /\ owed = [k \in Keys |-> 0] /\ over = FALSE
Full == occupant[2] # 0
Active == Full /\ head # 0
Due(i) == base + rel[i]
Present(k) == \E i \in Slots : occupant[i] = k
Allowed(k,i) ==
    IF Present(k) THEN occupant[i] = k /\ Due(i) <= now
    ELSE IF ~Full THEN i = (IF occupant[1] = 0 THEN 1 ELSE 2)
    ELSE IF Active THEN i = head /\ cache <= now
    ELSE Due(i) <= now
Spend(k,i) ==
    /\ Allowed(k,i)
    /\ now' = now
    /\ base' = IF now+Cost-base > 5 THEN (now \div 2)*2 ELSE base
    /\ occupant' = [occupant EXCEPT ![i] = k]
    /\ rel' = [j \in Slots |-> IF j = i THEN now+Cost-base'
              ELSE IF Fault = "early" /\ base' > base
              THEN (Sub(Due(j),(base'+1))) ELSE (Sub(Due(j),base'))]
    /\ head' = IF occupant[i] = 0 THEN head
               ELSE IF Active /\ i = head THEN 3-head ELSE 0
    /\ cache' = IF head' = 0 \/ occupant'[2] = 0 THEN 0
                ELSE IF Fault = "stale" /\ Active THEN cache
                ELSE base' + rel'[head']
    /\ over' = (over \/ owed[k] > 0)
    /\ owed' = [owed EXCEPT ![k] = Cost]
Tick ==
    LET shift == IF now = 5 THEN 4 ELSE 0 IN
    /\ now' = now+1-shift
    /\ base' = IF shift = 0 THEN base ELSE 0
    /\ rel' = [i \in Slots |-> (Sub((Sub(Due(i),shift)),base'))]
    /\ cache' = Sub(cache,shift)
    /\ owed' = [k \in Keys |-> Sub(owed[k],1)]
    /\ UNCHANGED <<head,occupant,over>>
Next == Tick \/ (\E k \in Keys, i \in Slots : Spend(k,i))
Spec == Init /\ [][Next]_vars
Conservation == ~over
HeadSync == Active => cache = Due(head) /\ cache <= Due(3-head)
Representation ==
    /\ base <= now
    /\ \A i \in Slots : rel[i] \in 0..5
    /\ \A k \in Keys : owed[k] > 0 =>
         \E i \in Slots : occupant[i] = k /\ Due(i) = now+owed[k]
=======================================================================
