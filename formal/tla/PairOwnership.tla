---------------------------- MODULE PairOwnership ----------------------------
EXTENDS Integers
\* Two independently spendable route cells, one shared account.
\* A maintenance writer may stall after retiring a unit of rate and
\* burst. Refill and local decisions can still proceed on either cell.
CONSTANTS EarlyRate, CopyCredit, DebitDenied
VARIABLES credit, cap, rate, pending, flight, earned, spent, account, ticks, passes
vars == <<credit,cap,rate,pending,flight,earned,spent,account,ticks,passes>>
Owners == 1..2
Sum(x) == x[1]+x[2]
Min(a,b) == IF a < b THEN a ELSE b
Init ==
    /\ cap = <<2,2>> /\ rate = <<1,1>> /\ credit \in [Owners -> 0..2]
    /\ pending = 0 /\ flight = 0 /\ earned = Sum(credit)
    /\ account = 4 /\ spent = 0 /\ ticks = 0 /\ passes = 0
Retire(i) ==
    /\ pending = 0 /\ rate[i] > 0 /\ passes < 3
    /\ pending' = 3-i /\ passes' = passes+1
    /\ cap' = [cap EXCEPT ![i] = @-1]
    /\ flight' = IF credit[i] = cap[i] THEN 1 ELSE 0
    /\ credit' = [credit EXCEPT ![i] = @-flight']
    /\ rate' = IF EarlyRate THEN [rate EXCEPT ![3-i] = @+1]
                           ELSE [rate EXCEPT ![i] = @-1]
    /\ UNCHANGED <<earned,spent,account,ticks>>
Install ==
    /\ pending \in Owners
    /\ cap' = [cap EXCEPT ![pending] = @+1]
    /\ credit' = [credit EXCEPT ![pending] = @+flight]
    /\ rate' = [rate EXCEPT ![pending] = @+1]
    /\ pending' = 0 /\ flight' = IF CopyCredit THEN flight ELSE 0
    /\ UNCHANGED <<earned,spent,account,ticks,passes>>
Tick ==
    /\ ticks < 3 /\ ticks' = ticks+1
    /\ credit' = [i \in Owners |-> Min(cap[i],credit[i]+rate[i])]
    /\ earned' = earned + Sum(credit') - Sum(credit)
    /\ UNCHANGED <<cap,rate,pending,flight,spent,account,passes>>
Pair(i) ==
    /\ account > 0
    /\ LET take == IF credit[i] > 0 THEN 1 ELSE 0
       IN /\ credit' = [credit EXCEPT ![i] = @-take]
          /\ spent' = spent + take
          /\ account' = account - (IF DebitDenied THEN 1 ELSE take)
    /\ UNCHANGED <<rate,cap,pending,flight,earned,ticks,passes>>
Next == Tick \/ Install \/ (\E i \in Owners : Retire(i) \/ Pair(i)) \/ UNCHANGED vars
Spec == Init /\ [][Next]_vars
Conservation == Sum(credit)+flight+spent = earned
Envelope == /\ Sum(rate) <= 2 /\ Sum(cap)+flight <= 4
            /\ earned <= 4+2*ticks
            /\ \A i \in Owners : credit[i] \in 0..cap[i]
Atomic == account+spent = 4
=============================================================================
