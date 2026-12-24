---------------------------- MODULE Exposure ----------------------------
EXTENDS Integers, FiniteSets

\* One atomic action represents one committed book transaction.
\* Abort, restart with durable state, exact retries and conflicts stutter.
CONSTANT Fault
VARIABLES epoch, authorized, held, spent, receipt, granted, stale
vars == <<epoch, authorized, held, spent, receipt, granted, stale>>

Requests == 1..3
Budgets == 1..4
\* count, aggregate principal, account A, account B
Initial == <<2, 5, 4, 4>>
Costs == << <<1,3,3,0>>, <<1,2,2,0>>, <<1,4,0,4>> >>
Init ==
    /\ epoch = 1 /\ authorized = Initial /\ granted = FALSE
    /\ held = <<0,0,0,0>> /\ spent = held /\ stale = FALSE
    /\ receipt = [i \in Requests |-> "new"]

Add(v, w) == [b \in Budgets |-> v[b] + w[b]]
Sub(v, w) == [b \in Budgets |-> v[b] - w[b]]
Fits(i) == \A b \in Budgets : spent[b] + held[b] + Costs[i][b] <= authorized[b]

Reserve(i) ==
    /\ receipt[i] = "new"
    /\ receipt' = [receipt EXCEPT ![i] = IF Fits(i) THEN "held" ELSE "declined"]
    /\ held' = IF Fits(i) THEN Add(held, Costs[i])
               ELSE IF Fault = "partial" THEN [held EXCEPT ![1] = @ + 1] ELSE held
    /\ UNCHANGED <<spent, granted, authorized>>

Finish(i, outcome) ==
    /\ receipt[i] = "held"
    /\ receipt' = [receipt EXCEPT ![i] = outcome]
    /\ held' = Sub(held, Costs[i])
    /\ spent' = IF outcome = "committed" THEN Add(spent, Costs[i]) ELSE spent
    /\ UNCHANGED <<granted, authorized>>

Grant ==
    /\ ~granted \/ Fault = "replay"
    /\ granted' = TRUE
    /\ authorized' = [authorized EXCEPT ![2] = @ + 3]
    /\ UNCHANGED <<receipt, held, spent>>

Write(e) ==
    /\ e = epoch \/ Fault = "unfenced"
    /\ stale' = (e # epoch)
    /\ epoch' = epoch
    /\ \/ Grant
       \/ \E i \in Requests : Reserve(i) \/ Finish(i, "committed") \/ Finish(i, "released")

Transfer ==
    /\ epoch < 3 /\ epoch' = epoch + 1
    /\ UNCHANGED <<authorized, held, spent, receipt, granted, stale>>

Next == Transfer \/ (\E e \in 1..epoch : Write(e)) \/ UNCHANGED vars

Total(b, state) ==
    (IF receipt[1] = state THEN Costs[1][b] ELSE 0) +
    (IF receipt[2] = state THEN Costs[2][b] ELSE 0) +
    (IF receipt[3] = state THEN Costs[3][b] ELSE 0)

Safe ==
    /\ ~stale
    /\ authorized = IF granted THEN <<2,8,4,4>> ELSE Initial
    /\ \A b \in Budgets :
        /\ held[b] = Total(b, "held")
        /\ spent[b] = Total(b, "committed")
        /\ held[b] + spent[b] <= authorized[b]
=============================================================================
