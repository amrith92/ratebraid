-------------------------------- MODULE Staged --------------------------------
EXTENDS Naturals, Sequences
CONSTANT Fault
Keys == {1,2,3}
Stripes == {0,1}
Stripe(k) == k % 2
VARIABLES jobs, pos, debt, clock, pending, callback, wrong, released
vars == <<jobs,pos,debt,clock,pending,callback,wrong,released>>
Time(i) == <<1,3,2>>[i]
Max(x,y) == IF x > y THEN x ELSE y
Decide(k,t) ==
    LET now == Max(clock[Stripe(k)],t)
        grant == debt[k] <= now
    IN [time |-> now, due |-> IF grant THEN now+3 ELSE debt[k],
        retry |-> IF grant THEN 0 ELSE debt[k]-now]
First(g,i) == /\ i \in pos..3 /\ Stripe(jobs[i]) = g
              /\ \A j \in pos..(i-1) : Stripe(jobs[j]) # g
Empty == [g \in Stripes |-> <<>>]
Init == /\ jobs \in [1..3 -> Keys] /\ pos = 1
        /\ debt = [k \in Keys |-> 0] /\ clock = [g \in Stripes |-> 0]
        /\ pending = Empty /\ callback = FALSE /\ wrong = FALSE /\ released = 0
Prepare(i) ==
    /\ i \in pos..3
    /\ LET k == jobs[i]
           g == Stripe(k)
       IN /\ (First(g,i) \/ Fault = "skip")
          /\ pending[g] = <<>>
          /\ pending' = [pending EXCEPT ![g] = <<i,Decide(k,Time(i))>>]
    /\ UNCHANGED <<jobs,pos,debt,clock,callback,wrong,released>>
Commit ==
    /\ ~callback /\ pos <= 3
    /\ LET k == jobs[pos]
           g == Stripe(k)
           fresh == Decide(k,Time(pos))
           chosen == IF pending[g] = <<>> THEN fresh ELSE pending[g][2]
       IN /\ wrong' = (wrong \/ chosen # fresh)
          /\ debt' = [debt EXCEPT ![k] = chosen.due]
          /\ clock' = [clock EXCEPT ![g] = chosen.time]
          /\ pending' = [pending EXCEPT ![g] = <<>>]
    /\ released' = IF Fault = "release" THEN 3 ELSE pos
    /\ pos' = pos+1 /\ callback' = TRUE /\ UNCHANGED jobs
Call(k) ==
    /\ callback
    /\ LET g == Stripe(k)
           v == Decide(k,2)
       IN /\ debt' = [debt EXCEPT ![k] = v.due]
          /\ clock' = [clock EXCEPT ![g] = v.time]
          /\ pending' = IF Fault = "stale" THEN pending ELSE [pending EXCEPT ![g] = <<>>]
    /\ callback' = FALSE /\ UNCHANGED <<jobs,pos,wrong,released>>
Return ==
    /\ callback /\ callback' = FALSE
    /\ pending' \in {Empty,pending}
    /\ UNCHANGED <<jobs,pos,debt,clock,wrong,released>>
Next == (\E i \in 1..3 : Prepare(i)) \/ Commit \/ Return
        \/ (\E k \in Keys : Call(k)) \/ (pos = 4 /\ UNCHANGED vars)
Spec == Init /\ [][Next]_vars
Refinement == ~wrong /\ released+1 = pos
=============================================================================
