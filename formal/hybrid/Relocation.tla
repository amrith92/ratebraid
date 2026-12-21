-------------------------- MODULE Relocation --------------------------
EXTENDS Naturals, FiniteSets, TLC
CONSTANT BrokenMove
Keys == 1..3
Slots == 1..2
Cells == 1..4
Cap == 2
MaxClock == 3
Allowed(k) == IF k=1 THEN Slots ELSE IF k=2 THEN {1} ELSE {2}
Rows(k) == IF k=1 THEN {1,3} ELSE IF k=2 THEN {1,4} ELSE {2,3}
Max(a,b) == IF a>b THEN a ELSE b
Min(a,b) == IF a<b THEN a ELSE b
Est(c,k) == Min(c[IF k=3 THEN 2 ELSE 1], c[IF k=2 THEN 4 ELSE 3])
Publish(c,k,d) == [i \in Cells |-> IF i \in Rows(k) THEN Max(c[i],d) ELSE c[i]]
Entry(k,d) == [k |-> k, d |-> d]
Empty == Entry(0,0)
VARIABLES now, truth, slots, cells, bad
vars == <<now, truth, slots, cells, bad>>
Live(s,i) == s[i].k # 0 /\ s[i].d > now
Residents(s,k) == {i \in Allowed(k): Live(s,i) /\ s[i].k=k}
Authority(s,c,k) == IF Residents(s,k) # {} THEN s[CHOOSE i \in Residents(s,k): TRUE].d ELSE Est(c,k)
Prepared(k) == Max(now,Authority(slots,cells,k))+1
TrueNext(k) == Max(now,truth[k])+1
Init == /\ now=0 /\ truth=[k \in Keys |-> 0]
        /\ slots=[i \in Slots |-> Empty]
        /\ cells=[i \in Cells |-> 0] /\ bad=FALSE
ChooseFirst(ss) == CHOOSE i \in ss: \A j \in ss: i<=j
Select(s,k) ==
  IF Residents(s,k)#{} THEN ChooseFirst(Residents(s,k))
  ELSE LET free == {i \in Allowed(k): ~Live(s,i)}
       IN IF free#{} THEN ChooseFirst(free)
          ELSE CHOOSE i \in Allowed(k): \A j \in Allowed(k): s[i].d<=s[j].d
Apply(x,k,d) ==
  LET i == Select(x.s,k)
      v == x.s[i]
      alt == IF Live(x.s,i) THEN {j \in Allowed(v.k) \ {i}: ~Live(x.s,j)} ELSE {}
  IN IF ~Live(x.s,i) \/ v.k=k
     THEN [s |-> [x.s EXCEPT ![i]=Entry(k,d)], c |-> x.c]
     ELSE IF alt # {}
          THEN LET j == ChooseFirst(alt)
               IN [s |-> [x.s EXCEPT ![j]=IF BrokenMove THEN Empty ELSE v, ![i]=Entry(k,d)], c |-> x.c]
          ELSE IF v.d<d
               THEN [s |-> [x.s EXCEPT ![i]=Entry(k,d)], c |-> Publish(x.c,v.k,v.d)]
               ELSE [s |-> x.s, c |-> Publish(x.c,k,d)]
RECURSIVE ApplyBatch(_, _)
ApplyBatch(x,ks) ==
  IF ks={} THEN x
  ELSE LET k == ChooseFirst(ks)
       IN ApplyBatch(Apply(x,k,Prepared(k)),ks\{k})
Attempt(ks) ==
  IF \A k \in ks: Prepared(k)<=now+Cap
  THEN LET x == ApplyBatch([s |-> slots,c |-> cells],ks)
       IN /\ slots'=x.s /\ cells'=x.c
          /\ truth'=[k \in Keys |-> IF k \in ks THEN TrueNext(k) ELSE truth[k]]
          /\ bad'=bad \/ (\E k \in ks: TrueNext(k)>now+Cap)
          /\ UNCHANGED now
  ELSE UNCHANGED vars
Tick == /\ now<MaxClock /\ now'=now+1
        /\ UNCHANGED <<truth,slots,cells,bad>>
Rebase == /\ now=MaxClock /\ now'=0
          /\ truth'=[k \in Keys |-> Max(0,truth[k]-now)]
          /\ cells'=[i \in Cells |-> Max(0,cells[i]-now)]
          /\ slots'=[i \in Slots |-> Entry(slots[i].k,Max(0,slots[i].d-now))]
          /\ UNCHANGED bad
Next == Tick \/ Rebase \/ (\E ks \in SUBSET Keys: ks#{} /\ Cardinality(ks)<=2 /\ Attempt(ks))
TypeOK == /\ now \in 0..MaxClock
          /\ truth \in [Keys -> 0..(MaxClock+Cap)]
          /\ cells \in [Cells -> 0..(MaxClock+Cap)]
          /\ slots \in [Slots -> [k:0..3,d:0..(MaxClock+Cap)]]
          /\ bad \in BOOLEAN
Placement == /\ \A i \in Slots: Live(slots,i) => i \in Allowed(slots[i].k)
             /\ \A k \in Keys: Cardinality(Residents(slots,k))<=1
Conservation == /\ ~bad
                /\ \A k \in Keys:
                    /\ Max(now,truth[k])<=Max(now,Authority(slots,cells,k))
                    /\ truth[k]<=now+Cap
=============================================================================
