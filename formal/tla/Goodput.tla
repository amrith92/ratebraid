---------------------------- MODULE Goodput ----------------------------
EXTENDS Naturals, FiniteSets
CONSTANT Fault
\* Arbitrary order within and across sets. One protected and one shared
\* permit, each refilling after two ticks. Key lifetime is three ticks.
VARIABLES t, p, s, due, grants, opened, unsafe
vars == <<t,p,s,due,grants,opened,unsafe>>
Keys == 1..3
Init == /\ t = 0 /\ p = 2 /\ s = 2
        /\ due = [i \in Keys |-> 0]
        /\ grants = 0 /\ opened = 0 /\ unsafe = FALSE
Refill(x) == IF x < 2 THEN x+1 ELSE 2
Tick == /\ t < 5 /\ t' = t+1
        /\ p' = Refill(p) /\ s' = Refill(s)
        /\ UNCHANGED <<due,grants,opened,unsafe>>
Try(k,verified) ==
    LET priv == (verified \/ Fault = "leak") /\ p = 2
        ready == priv \/ s = 2
        eligible == due[k] <= t \/ Fault = "forget"
        accepted == ready /\ eligible
        pay == accepted /\ Fault # "free"
        write == accepted \/ (Fault = "phantom" /\ eligible)
    IN /\ t' = t
       /\ p' = IF pay /\ priv THEN p-2 ELSE p
       /\ s' = IF pay /\ ~priv THEN s-2 ELSE s
       /\ grants' = IF accepted THEN grants+1 ELSE grants
       /\ opened' = IF accepted /\ ~verified THEN opened+1 ELSE opened
       /\ due' = IF write THEN [due EXCEPT ![k] = t+3] ELSE due
       /\ unsafe' =(unsafe \/ (accepted /\ due[k] > t) \/ (write # accepted))
Next == Tick \/ (\E k \in Keys, v \in BOOLEAN : Try(k,v))
Spec == Init /\ [][Next]_vars
Conservation == /\ ~unsafe /\ 2*grants+p+s <= 4+2*t
                /\ 2*opened+s <= 2+t
=============================================================================
