------------------------- MODULE PinnedBucket -------------------------
EXTENDS Naturals
CONSTANTS LostCAS, Early, StaleReject
Threads == 1..2
H == 4
Period == 2
Max(a,b) == IF a > b THEN a ELSE b
Min(a,b) == IF a < b THEN a ELSE b
VARIABLES now, finish, held, credit, last, valid
vars == <<now, finish, held, credit, last, valid>>
Idle == <<0,0,0>>
Available(t) == Min(H, credit + t - last)
Init ==
    /\ now = 0 /\ finish \in {0,H}
    /\ held = [i \in Threads |-> Idle]
    /\ credit = H - finish /\ last = 0 /\ valid = TRUE

Tick ==
    /\ now < 5 /\ now' = now+1
    /\ UNCHANGED <<finish, held, credit, last, valid>>

Read(i) ==
    /\ held[i] = Idle
    /\ held' = [held EXCEPT ![i] = <<1,finish,0>>]
    /\ UNCHANGED <<now, finish, credit, last, valid>>

Sample(i) ==
    LET seen == held[i][2]
        wait == seen - now - (H - Period)
    IN /\ held[i][1] = 1
       /\ IF wait > (IF Early THEN 1 ELSE 0)
          THEN /\ held' = [held EXCEPT ![i] = Idle]
               /\ valid' = (valid /\ seen = finish /\ wait = Period - Available(now))
          ELSE /\ held' = [held EXCEPT ![i] = <<2,seen,now>>]
               /\ UNCHANGED valid
       /\ UNCHANGED <<now, finish, credit, last>>

Refresh(i) ==
    LET sample == held[i][3]
        wait == finish - sample - (H - Period)
    IN /\ held[i][1] = 2
       /\ IF wait > (IF Early THEN 1 ELSE 0)
          THEN IF StaleReject
               THEN /\ held' = [held EXCEPT ![i] = Idle]
                    /\ valid' = (valid /\ wait = Period - Available(now))
               ELSE /\ held' = [held EXCEPT ![i] = <<1,finish,0>>]
                    /\ UNCHANGED valid
          ELSE /\ held' = [held EXCEPT ![i] = <<3,finish,sample>>]
               /\ UNCHANGED valid
       /\ UNCHANGED <<now,finish,credit,last>>

Exchange(i) ==
    LET seen == held[i][2]
        sample == Max(last, held[i][3])
    IN /\ held[i][1] = 3
       /\ IF seen = finish \/ LostCAS
          THEN /\ held' = [held EXCEPT ![i] = Idle]
               /\ finish' = Max(seen,held[i][3]) + Period
               /\ valid' = (valid /\ last <= sample /\ Available(sample) >= Period)
               /\ last' = sample /\ credit' = Available(sample) - Period
          ELSE /\ held' = [held EXCEPT ![i] = <<1,finish,0>>]
               /\ UNCHANGED <<finish, valid, last, credit>>
       /\ UNCHANGED now

Next == Tick \/ \E i \in Threads : Read(i) \/ Sample(i) \/ Refresh(i) \/ Exchange(i)
Spec == Init /\ [][Next]_vars
Refinement == valid /\ credit >= 0 /\ finish = last + H - credit
=============================================================================
