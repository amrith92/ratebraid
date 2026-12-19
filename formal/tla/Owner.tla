----------------------------- MODULE Owner -----------------------------
EXTENDS Naturals, TLC
CONSTANT Fault
Keys == 0..2
Workers == 0..1
Senders == 0..1
Home(k) == k % 2
VARIABLES debts, owed, phase, key, answer, unsafe
vars == <<debts,owed,phase,key,answer,unsafe>>
Init == /\ debts = [w \in Workers |-> {}]
        /\ owed = {}
        /\ phase = [s \in Senders |-> 0]
        /\ key = [s \in Senders |-> 0]
        /\ answer = [s \in Senders |-> FALSE]
        /\ unsafe = FALSE
Post(s,k) ==
    /\ phase[s] = 0
    /\ key' = [key EXCEPT ![s] = k]
    /\ phase' = [phase EXCEPT ![s] = 1]
    /\ UNCHANGED <<debts,owed,answer,unsafe>>
Serve(s,w) ==
    LET k == key[s]
        ok == k \notin debts[w]
    IN /\ phase[s] = 1
       /\ (w = Home(k) \/ Fault = "split")
       /\ debts' = [debts EXCEPT ![w] = @ \cup {k}]
       /\ unsafe' = (unsafe \/ (ok /\ k \in owed))
       /\ owed' = owed \cup {k}
       /\ answer' = [answer EXCEPT ![s] = ok]
       /\ phase' = [phase EXCEPT ![s] = 2]
       /\ UNCHANGED key
Poll(s) ==
    /\ phase[s] = 2
    /\ phase' = [phase EXCEPT ![s] = 0]
    /\ UNCHANGED <<debts,owed,key,answer,unsafe>>
Stale(s) ==
    /\ Fault = "stale" /\ phase[s] = 1 /\ answer[s]
    /\ unsafe' = (unsafe \/ key[s] \in owed)
    /\ owed' = owed \cup {key[s]}
    /\ phase' = [phase EXCEPT ![s] = 0]
    /\ UNCHANGED <<debts,key,answer>>
Direct(k) ==
    LET w == Home(k)
    IN /\ unsafe' = (unsafe \/ (k \notin debts[w] /\ k \in owed))
       /\ debts' = [debts EXCEPT ![w] = @ \cup {k}]
       /\ owed' = owed \cup {k}
       /\ UNCHANGED <<phase,key,answer>>
Expire(k) ==
    /\ k \in owed
    /\ owed' = owed \ {k}
    /\ debts' = [w \in Workers |-> debts[w] \ {k}]
    /\ UNCHANGED <<phase,key,answer,unsafe>>
Forget(w) ==
    /\ Fault = "forget"
    /\ debts' = [debts EXCEPT ![w] = {}]
    /\ UNCHANGED <<owed,phase,key,answer,unsafe>>
Next == (\E s \in Senders : (\E k \in Keys : Post(s,k)) \/ Poll(s) \/ Stale(s)
                       \/ (\E w \in Workers : Serve(s,w)))
        \/ (\E k \in Keys : Direct(k) \/ Expire(k))
        \/ (\E w \in Workers : Forget(w))
Spec == Init /\ [][Next]_vars
Conservation == ~unsafe
Exact == \A w \in Workers : debts[w] = {k \in owed : Home(k) = w}
=============================================================================
