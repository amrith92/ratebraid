----------------------------- MODULE Ordered -----------------------------
EXTENDS Naturals, Sequences, FiniteSets
CONSTANT Early, Partial, Skip, Overwrite
P == 1..2
K == 1..3
Id == P \X K
Tag(k) == IF k = 3 THEN 2 ELSE 1
VARIABLES q, bank, debt, intact
vars == <<q,bank,debt,intact>>
Init == /\ q = [p \in P |-> <<>>]
        /\ bank = [p \in P |-> 0]
        /\ debt = [i \in Id |-> 0]
        /\ intact = TRUE
Dec(n) == IF n > 0 THEN n-1 ELSE 0
Tick(p) ==
  /\ q' = [q EXCEPT ![p] = [j \in DOMAIN q[p] |-> <<q[p][j][1],Dec(q[p][j][2])>>]]
  /\ bank' = [bank EXCEPT ![p] = Dec(@)]
  /\ debt' = [i \in Id |-> IF i[1] = p THEN Dec(debt[i]) ELSE debt[i]]
  /\ UNCHANGED intact
Drop(p,n) ==
  /\ n \in 1..Len(q[p])
  /\ Early \/ q[p][n][2] = 0
  /\ q' = [q EXCEPT ![p] = SubSeq(@,n+1,Len(@))]
  /\ UNCHANGED <<bank,debt,intact>>
Hit(p,k) == \E j \in DOMAIN q[p] :
  /\ (~Skip \/ j = 1) /\ q[p][j][1] = Tag(k) /\ q[p][j][2] > 0
Block(p,k) == bank[p] > 0 \/ Hit(p,k)
Used == Len(q[1])+Len(q[2])
Add(old,k) == Append(old,<<Tag(k),2>>)
Batch(S,k) ==
  LET ok == \A p \in S: ~Block(p,k)
      take == {p \in S: ok \/ (Partial /\ ~Block(p,k))}
      use == {p \in take: Used + Cardinality({i \in take: i <= p}) <= 2}
  IN /\ q' = [p \in P |-> IF p \in use THEN
              Add(IF Overwrite THEN <<>> ELSE q[p],k) ELSE q[p]]
     /\ bank' = [p \in P |-> IF p \in take \ use THEN 2 ELSE bank[p]]
     /\ debt' = [i \in Id |-> IF i[1] \in take /\ i[2] = k THEN 2 ELSE debt[i]]
     /\ intact' = (ok \/ (debt' = debt /\ q' = q /\ bank' = bank))
Next == (\E p \in P: Tick(p) \/ (\E n \in 1..2: Drop(p,n)))
        \/ (\E S \in {{1},{2},P}, k \in K: Batch(S,k))
Conservation == \A i \in Id: debt[i] > 0 => Block(i[1],i[2])
Atomicity == intact
OrderedSlots == /\ Used <= 2
                /\ \A p \in P: \A j \in 2..Len(q[p]): q[p][j-1][2] <= q[p][j][2]
=============================================================================
