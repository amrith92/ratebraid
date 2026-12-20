-------------------------------- MODULE Three --------------------------------
EXTENDS Naturals, Sequences, FiniteSets
CONSTANT Fault
Keys == 0..3
Stripes == 0..2
G(k) == k % 3
Time(i) == <<1,3,2>>[i]
Max(x,y) == IF x > y THEN x ELSE y
Remaining(d,t) == IF d > t THEN d-t ELSE 0
Base(k) == IF k = 0 THEN 2 ELSE IF k = 2 THEN 3 ELSE 0
\* The reserve carries key 0. Ordinary descriptors alone cannot see it.
Pair(k) == IF k = 0 THEN 0 ELSE Base(k)
VARIABLES jobs, pos, due, clock, valid, cb, wrong, released, stopped, spent
vars == <<jobs,pos,due,clock,valid,cb,wrong,released,stopped,spent>>
Init ==
    /\ jobs \in [1..3 -> Keys] /\ pos = 1
    /\ due = [k \in Keys |-> Base(k)]
    /\ spent = [k \in Keys |-> 0]
    /\ clock = [g \in Stripes |-> 0]
    /\ valid = IF Cardinality({G(jobs[i]) : i \in 1..3}) = 3 \/ Fault = "collision"
               THEN Stripes ELSE {}
    /\ cb = FALSE /\ wrong = FALSE /\ released = 0 /\ stopped = FALSE

Apply(k,t,callback) ==
    LET g == G(k)
        now == Max(t,clock[g])
        \* Crossing 3 models the scalar rebase. An old descriptor interpreted
        \* in the new epoch would shift the decoded deadline.
        translated == clock[g] < 3 /\ now >= 3
        use == ~callback /\ g \in valid /\ (k # 0 \/ Fault = "reserve")
               /\ (~translated \/ Fault = "translation")
        chosen == IF use THEN Pair(k) + (IF translated THEN 3 ELSE 0) ELSE due[k]
        allow == chosen <= now
    IN /\ wrong' = (wrong \/ Remaining(chosen,now) # Remaining(due[k],now))
       /\ due' = [due EXCEPT ![k] = IF allow THEN now+3 ELSE @]
       /\ spent' = [spent EXCEPT ![k] = IF allow THEN @+1 ELSE @]
       /\ clock' = [clock EXCEPT ![g] = now]
       /\ valid' = IF (callback /\ Fault = "stale") \/ (~callback /\ Fault = "collision")
                    THEN valid ELSE valid \ {g}

Commit ==
    /\ ~stopped /\ ~cb /\ pos <= 3
    /\ Apply(jobs[pos],Time(pos),FALSE)
    /\ released' = IF Fault = "release" THEN 3 ELSE pos
    /\ pos' = pos+1 /\ cb' = TRUE
    /\ UNCHANGED <<jobs,stopped>>

Call(k) ==
    /\ cb /\ Apply(k,1,TRUE) /\ cb' = FALSE
    /\ UNCHANGED <<jobs,pos,released,stopped>>
Resume ==
    /\ cb /\ cb' = FALSE /\ stopped' \in BOOLEAN
    /\ UNCHANGED <<jobs,pos,released,due,clock,valid,wrong,spent>>
Next == Commit \/ Resume \/ (\E k \in Keys : Call(k))
        \/ ((pos = 4 \/ stopped) /\ UNCHANGED vars)
Spec == Init /\ [][Next]_vars
Conservation ==
    /\ ~wrong /\ released+1 = pos
    /\ \A k \in Keys :
        3*spent[k] + 3 - Remaining(due[k],clock[G(k)]) <= 3-Base(k)+clock[G(k)]
=============================================================================
