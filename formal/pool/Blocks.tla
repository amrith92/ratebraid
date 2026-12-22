----------------------------- MODULE Blocks -----------------------------
EXTENDS Naturals, Sequences, FiniteSets
CONSTANT Early, Partial, Skip, Alias
P == 1..2
B == 1..2
K == 1..2
Id == P \X K
VARIABLES dir, page, bank, debt, intact
vars == <<dir,page,bank,debt,intact>>
Init == /\ dir = [p \in P |-> <<>>] /\ page = [b \in B |-> <<>>]
        /\ bank = [p \in P |-> 0] /\ debt = [i \in Id |-> 0] /\ intact = TRUE
Dec(n) == IF n > 0 THEN n-1 ELSE 0
Own(p,b) == \E j \in DOMAIN dir[p]: dir[p][j] = b
Free == {b \in B: ~\E p \in P: Own(p,b)}
Age(v) == [j \in DOMAIN v |-> <<v[j][1], Dec(v[j][2])>>]
Tick(p) ==
  /\ page' = [b \in B |-> IF Own(p,b) THEN Age(page[b]) ELSE page[b]]
  /\ bank' = [bank EXCEPT ![p] = Dec(@)]
  /\ debt' = [i \in Id |-> IF i[1] = p THEN Dec(debt[i]) ELSE debt[i]]
  /\ UNCHANGED <<dir,intact>>
Drop(p) ==
  /\ Len(dir[p]) > 0
  /\ LET v == page[Head(dir[p])] IN Early \/ v[Len(v)][2] = 0
  /\ dir' = [dir EXCEPT ![p] = Tail(@)]
  /\ UNCHANGED <<page,bank,debt,intact>>
Hit(p,k) == \E b \in B: Own(p,b) /\
    (\E j \in DOMAIN page[b]: (~Skip \/ j = 1) /\ page[b][j][1] = k /\ page[b][j][2] > 0)
Block(p,k) == bank[p] > 0 \/ Hit(p,k)
TailRoom(p) == Len(dir[p]) > 0 /\ Len(page[dir[p][Len(dir[p])]]) < 2
Batch(S,k) ==
  LET ok == \A p \in S: ~Block(p,k)
      take == {p \in S: ok \/ (Partial /\ ~Block(p,k))}
      grow == {p \in take: ~TailRoom(p)}
      rank(p) == Cardinality({i \in grow: i <= p})
      use == {p \in grow: rank(p) <= Cardinality(Free)}
      dest(p) == IF p \in use THEN
                   (IF (Alias \/ rank(p) = 1) /\ 1 \in Free THEN 1 ELSE 2)
                 ELSE dir[p][Len(dir[p])]
      store == (take \ grow) \cup use
      fill(b) == {p \in store: dest(p) = b}
  IN /\ dir' = [p \in P |-> IF p \in use THEN Append(dir[p],dest(p)) ELSE dir[p]]
     /\ page' = [b \in B |-> IF fill(b) = {} THEN page[b]
                  ELSE Append(IF b \in Free THEN <<>> ELSE page[b],<<k,2>>)]
     /\ bank' = [p \in P |-> IF p \in grow \ use THEN 2 ELSE bank[p]]
     /\ debt' = [i \in Id |-> IF i[1] \in take /\ i[2] = k THEN 2 ELSE debt[i]]
     /\ intact' = (ok \/ (debt' = debt /\ dir' = dir /\ page' = page /\ bank' = bank))
Next == (\E p \in P: Tick(p) \/ Drop(p)) \/ (\E S \in {{1},{2},P}, k \in K: Batch(S,k))
Conservation == \A i \in Id: debt[i] > 0 => Block(i[1],i[2])
Atomicity == intact
Exclusive == /\ \A b \in B: ~(Own(1,b) /\ Own(2,b))
             /\ \A p \in P: Len(dir[p]) <= 2 /\ (Len(dir[p]) = 2 => dir[p][1] # dir[p][2])
             /\ \A b \in B: Len(page[b]) <= 2
=============================================================================
