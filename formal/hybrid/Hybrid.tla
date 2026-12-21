------------------------------ MODULE Hybrid ------------------------------
EXTENDS Naturals, FiniteSets, TLC
CONSTANT BrokenSpill
Keys == 1..3
Cells == 1..4
Cap == 2
MaxClock == 3
Rows(k) == IF k = 1 THEN {1,3} ELSE IF k = 2 THEN {1,4} ELSE {2,3}
Max(a,b) == IF a > b THEN a ELSE b
Min(a,b) == IF a < b THEN a ELSE b
Est(c,k) == Min(c[IF k=3 THEN 2 ELSE 1],c[IF k=2 THEN 4 ELSE 3])
Publish(c,k,d) == [i \in Cells |-> IF i \in Rows(k) THEN Max(c[i],d) ELSE c[i]]
VARIABLES now, truth, exact, tat, cells, bad
vars == <<now,truth,exact,tat,cells,bad>>
Authority(e,t,c,k) == IF e=k /\ now<t THEN t ELSE Est(c,k)
Prepared(k) == Max(now,Authority(exact,tat,cells,k))+1
TrueNext(k) == Max(now,truth[k])+1
Init == /\ now=0
        /\ truth=[k \in Keys |-> 0]
        /\ exact=0 /\ tat=0
        /\ cells=[i \in Cells |-> 0]
        /\ bad=FALSE
(* Prepare all distinct targets before writes; migration of other targets does not change ghost debt. *)
Apply(x,k,d) ==
  IF x.e=0 \/ x.t<=now \/ x.e=k
  THEN [e |-> k,t |-> d,c |-> x.c]
  ELSE IF x.t<d
       THEN [e |-> k,t |-> d,
             c |-> IF BrokenSpill THEN x.c ELSE Publish(x.c,x.e,x.t)]
       ELSE [e |-> x.e,t |-> x.t,c |-> Publish(x.c,k,d)]
RECURSIVE ApplyBatch(_, _)
ApplyBatch(x, ks) ==
  IF ks={} THEN x
  ELSE LET k == CHOOSE q \in ks : \A r \in ks : q<=r
       IN ApplyBatch(Apply(x,k,Prepared(k)),ks\{k})
Attempt(ks) ==
  IF \A k \in ks : Prepared(k)<=now+Cap
  THEN LET x == ApplyBatch([e |-> exact,t |-> tat,c |-> cells],ks)
       IN /\ exact'=x.e /\ tat'=x.t /\ cells'=x.c
          /\ truth'=[k \in Keys |-> IF k \in ks THEN TrueNext(k) ELSE truth[k]]
          /\ bad'=bad \/ (\E k \in ks : TrueNext(k)>now+Cap)
          /\ UNCHANGED now
  ELSE UNCHANGED vars
Tick == /\ now<MaxClock /\ now'=now+1
        /\ UNCHANGED <<truth,exact,tat,cells,bad>>
Reclaim == /\ exact # 0 /\ tat<=now
           /\ exact'=0 /\ tat'=0
           /\ UNCHANGED <<now,truth,cells,bad>>
Rebase == /\ now=MaxClock
          /\ truth'=[k \in Keys |-> Max(0,truth[k]-now)]
          /\ cells'=[i \in Cells |-> Max(0,cells[i]-now)]
          /\ tat'=Max(0,tat-now)
          /\ now'=0
          /\ UNCHANGED <<exact,bad>>
Next == Tick \/ Reclaim \/ Rebase \/ (\E ks \in SUBSET Keys : ks # {} /\ Cardinality(ks)<=2 /\ Attempt(ks))
TypeOK == /\ now \in 0..MaxClock
          /\ truth \in [Keys -> 0..(MaxClock+Cap)]
          /\ exact \in 0..3 /\ tat \in 0..(MaxClock+Cap)
          /\ cells \in [Cells -> 0..(MaxClock+Cap)]
          /\ bad \in BOOLEAN
Conservation == /\ ~bad
                /\ \A k \in Keys :
                  /\ Max(now,truth[k]) <= Max(now,Authority(exact,tat,cells,k))
                  /\ truth[k] <= now+Cap
=============================================================================
