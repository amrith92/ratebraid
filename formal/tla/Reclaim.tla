------------------------------- MODULE Reclaim -------------------------------
EXTENDS Naturals
CONSTANTS Replay, Partial
VARIABLES a, b, source, granted, charged, tick, envelope, protected
vars == <<a,b,source,granted,charged,tick,envelope,protected>>
Min(x,y) == IF x < y THEN x ELSE y
Excess(x) == IF x > 4 THEN x-4 ELSE 0
Init ==
    /\ a = 4 /\ b = 4 /\ source = 2 /\ tick = 0
    /\ granted = 0 /\ charged = 0 /\ envelope = 8 /\ protected = TRUE

\* A common clock and the existing ordered composition locks serialize these
\* transitions. Different rates and refill sizes exercise partial transfers.
Refill ==
    LET x == a+1
        y == b+2
        copies == IF Replay THEN 2 ELSE 1
    IN /\ tick < 7 /\ tick' = tick+1
       /\ a' = Min(4,x+copies*Excess(y)) /\ b' = Min(4,y+copies*Excess(x))
       /\ envelope' = Min(8,envelope+3)
       /\ protected' = (protected /\ a' >= Min(4,x) /\ b' >= Min(4,y))
       /\ source' = Min(3,source+2)
       /\ UNCHANGED <<granted,charged>>

Spend(left) ==
    LET funded == (IF left THEN a ELSE b) >= 2
        ok == funded /\ source > 0
        debit == IF ok \/ (Partial /\ funded) THEN 2 ELSE 0
    IN /\ a' = IF left THEN a-debit ELSE a
       /\ b' = IF left THEN b ELSE b-debit
       /\ source' = IF ok THEN source-1 ELSE source
       /\ charged' = charged + debit
       /\ granted' = IF ok THEN granted+1 ELSE granted
       /\ envelope' = IF ok THEN envelope-2 ELSE envelope
       /\ UNCHANGED <<protected,tick>>
Next == Refill \/ Spend(TRUE) \/ Spend(FALSE)
Spec == Init /\ [][Next]_vars
Conservation == /\ protected /\ a+b = envelope /\ 2*granted = charged
                /\ a \in 0..4 /\ b \in 0..4 /\ charged + a + b <= 8 + tick*3
=============================================================================
