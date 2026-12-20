---------------------------- MODULE Survival ----------------------------
EXTENDS Naturals, FiniteSets
CONSTANT Fault
\* Two disjoint lanes, one ticket slot, two principals plus a third
\* competing for capacity. Ticket lifetime exceeds ledger lifetime so
\* a replay can be distinguished from rejection by the key check.
Keys == 1..3
Lanes == 0..1
VARIABLES t, who, expiry, spent, due, lane, balance, paid, unsafe
vars == <<t,who,expiry,spent,due,lane,balance,paid,unsafe>>
Live(i) == {j \in Keys : due[j] > t /\ lane[j] = i}
Init == /\ t = 0 /\ who = 0 /\ expiry = 0 /\ spent = FALSE
        /\ due = [j \in Keys |-> 0] /\ lane = [j \in Keys |-> 0]
        /\ balance = [i \in Lanes |-> 1] /\ paid = [i \in Lanes |-> 0]
        /\ unsafe = FALSE
Issue(k) ==
    /\ (expiry <= t \/ (Fault = "remint" /\ spent))
    /\ who' = k /\ expiry' = t+3 /\ spent' = FALSE
    /\ unsafe' = (unsafe \/ expiry > t)
    /\ UNCHANGED <<t,due,lane,balance,paid>>
Tick == /\ t < 4 /\ t' = t+1 /\ balance' = [i \in Lanes |-> 1]
        /\ UNCHANGED <<who,expiry,spent,due,lane,paid,unsafe>>
Try(k,i) ==
    LET credential == i=1
        valid == ~credential \/ (who=k /\ expiry>t /\ ~spent)
        pass == ~credential \/ ((who=k \/ Fault="foreign") /\
                (expiry>t \/ Fault="stale") /\ (~spent \/ Fault="replay"))
        ready == balance[i]>0 /\ (Cardinality(Live(i))<1 \/ Fault="overdraw")
        grant == pass /\ ready /\ due[k]<=t
        charge == grant /\ Fault # "free"
        burn == credential /\ (grant \/ (Fault="burn" /\ valid /\ due[k]>t))
    IN /\ UNCHANGED <<t,who,expiry>>
       /\ spent' = (spent \/ burn)
       /\ due' = IF grant THEN [due EXCEPT ![k] = t+2] ELSE due
       /\ lane' = IF grant THEN [lane EXCEPT ![k] = i] ELSE lane
       /\ balance' = IF charge THEN [balance EXCEPT ![i] = 0] ELSE balance
       /\ paid' = IF grant THEN [paid EXCEPT ![i] = @+1] ELSE paid
       /\ unsafe' = (unsafe \/ (grant /\ ~valid) \/ (burn /\ ~grant))
Next == Tick \/ (\E k \in Keys : Issue(k) \/ (\E i \in Lanes : Try(k,i)))
Spec == Init /\ [][Next]_vars
Conservation == /\ ~unsafe
                /\ \A i \in Lanes : Cardinality(Live(i)) <= 1 /\ paid[i]+balance[i] <= t+1
=============================================================================
