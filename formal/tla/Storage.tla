------------------------------- MODULE Storage -------------------------------
EXTENDS Naturals, TLC
CONSTANT Mutation
\* One exact slot, three identities, two rows. 1 and 3 alias in both rows.
\* Every action runs under the stripe lock. A pair reads the same snapshot.
Keys == 1..3
Cells == 1..3
Cap == 2
VARIABLES owner, deadline, cells, actual
vars == <<owner, deadline, cells, actual>>
Max(a,b) == IF a > b THEN a ELSE b
Min(a,b) == IF a < b THEN a ELSE b
Dec(x) == IF x = 0 THEN 0 ELSE x - 1
Row(k) == 2 + (k % 2)
Estimate(k) == Min(cells[1], cells[Row(k)])
Read(k) == IF owner = k THEN deadline ELSE Estimate(k)
Plan(k) == IF Mutation = "forget" /\ owner # k /\ deadline = 0
           THEN 0 ELSE Read(k)
Store(k,v,c) == [j \in Cells |-> IF j = 1 \/ j = Row(k) THEN
                 (IF Mutation = "overwrite" THEN v ELSE Max(c[j],v)) ELSE c[j]]

Init == /\ owner = 0 /\ deadline = 0
        /\ cells = [j \in Cells |-> 0] /\ actual = [k \in Keys |-> 0]
Tick == /\ deadline' = Dec(deadline) /\ UNCHANGED owner
        /\ cells' = [j \in Cells |-> Dec(cells[j])]
        /\ actual' = [k \in Keys |-> Dec(actual[k])]
Expire == /\ owner # 0 /\ (deadline = 0 \/ Mutation = "evict")
          /\ owner' = 0 /\ deadline' = 0 /\ UNCHANGED <<cells,actual>>
Single(k) ==
    /\ Plan(k) < Cap
    /\ actual' = [actual EXCEPT ![k] = @ + 1]
    /\ IF owner = k \/ deadline = 0
       THEN /\ owner' = k /\ deadline' = Plan(k) + 1 /\ UNCHANGED cells
       ELSE /\ UNCHANGED <<owner,deadline>> /\ cells' = Store(k,Plan(k)+1,cells)
\* Two distinct siblings both see the vacant slot. First wins, second spills.
Pair(a,b) ==
    /\ a # b /\ deadline = 0 /\ Plan(a) < Cap /\ Plan(b) < Cap
    /\ actual' = [actual EXCEPT ![a] = @ + 1, ![b] = @ + 1]
    /\ owner' = a /\ deadline' = Plan(a) + 1
    /\ cells' = IF Mutation = "lose" THEN cells ELSE Store(b, Plan(b)+1,cells)
Next == Tick \/ Expire \/ (\E k \in Keys : Single(k)) \/ (\E a,b \in Keys : Pair(a,b))
Spec == Init /\ [][Next]_vars
DebtPreserved == \A k \in Keys : actual[k] <= Read(k) /\ actual[k] <= Cap
=============================================================================
