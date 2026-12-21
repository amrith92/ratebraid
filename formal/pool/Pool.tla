-------------------------- MODULE Pool --------------------------
EXTENDS Naturals, FiniteSets, TLC
CONSTANT BrokenRelease, BrokenOwnership
P == 1..2
K == 1..2
Cap == 1
Horizon == 2
Max(a,b) == IF a>b THEN a ELSE b
Entry(p,k,d) == [p |-> p,k |-> k,d |-> d]
Empty == Entry(0,0,0)
VARIABLES now, truth, reserve, cold, owner, page, bad, isolationBad
vars == <<now,truth,reserve,cold,owner,page,bad,isolationBad>>
Live(e,p) == e.p=p /\ e.d>now[p]
Authority(x,p,k) ==
    IF Live(x.r[p],p) /\ x.r[p].k=k THEN x.r[p].d
    ELSE IF x.o=p /\ Live(x.e,p) /\ x.e.k=k THEN x.e.d ELSE x.c[p]
State == [r |-> reserve,c |-> cold,o |-> owner,e |-> page]
Prepared(p,k) == Max(now[p],Authority(State,p,k))+1
TrueNext(p,k) == Max(now[p],truth[p][k])+1
Init == /\ now=[p \in P |-> 0]
        /\ truth=[p \in P |-> [k \in K |-> 0]]
        /\ reserve=[p \in P |-> Empty]
        /\ cold=[p \in P |-> 0]
        /\ owner=0 /\ page=Empty /\ bad=FALSE /\ isolationBad=FALSE
Apply(x,p,k,d) ==
    LET e == Entry(p,k,d) IN
    IF ~Live(x.r[p],p) \/ x.r[p].k=k
    THEN IF x.o=p /\ Live(x.e,p) /\ x.e.k=k
         THEN [x EXCEPT !.e=e]
         ELSE [x EXCEPT !.r[p]=e]
    ELSE IF x.o=p /\ Live(x.e,p) /\ x.e.k=k
         THEN [x EXCEPT !.e=e]
    ELSE IF x.o=0 \/ (x.o=p /\ ~Live(x.e,p)) \/ BrokenOwnership
         THEN [x EXCEPT !.o=p,!.e=e]
    ELSE IF x.r[p].d<d
         THEN [x EXCEPT !.c[p]=Max(x.c[p],x.r[p].d),!.r[p]=e]
    ELSE [x EXCEPT !.c[p]=Max(x.c[p],d)]
RECURSIVE ApplyBatch(_,_,_)
ApplyBatch(x,ks,p) ==
    IF p>2 THEN x
    ELSE ApplyBatch(IF ks[p]=0 THEN x ELSE Apply(x,p,ks[p],Prepared(p,ks[p])),ks,p+1)
Attempt(ks) ==
    IF \A p \in P: ks[p]=0 \/ Prepared(p,ks[p])<=now[p]+Cap
    THEN LET x==ApplyBatch(State,ks,1) IN
        /\ reserve'=x.r /\ cold'=x.c /\ owner'=x.o /\ page'=x.e
        /\ truth'=[p \in P |-> [k \in K |-> IF ks[p]=k THEN TrueNext(p,k) ELSE truth[p][k]]]
        /\ bad'=(bad \/ (\E p \in P: ks[p]#0 /\ TrueNext(p,ks[p])>now[p]+Cap))
        /\ isolationBad'=(isolationBad \/
            (\E p \in P: ks[p]=0 /\
              (reserve[p]#x.r[p] \/ cold[p]#x.c[p] \/
                (owner=p /\ Live(page,p) /\ (x.o#p \/ x.e#page)))))
        /\ UNCHANGED now
    ELSE UNCHANGED vars
Tick(p) == /\ now[p]<Horizon /\ now'=[now EXCEPT ![p]=@+1]
           /\ UNCHANGED <<truth,reserve,cold,owner,page,bad,isolationBad>>
Rebase(p) == /\ now[p]=Horizon /\ now'=[now EXCEPT ![p]=0]
             /\ truth'=[truth EXCEPT ![p]=[k \in K |-> Max(0,truth[p][k]-now[p])]]
             /\ reserve'=[reserve EXCEPT ![p]=Entry(reserve[p].p,reserve[p].k,Max(0,reserve[p].d-now[p]))]
             /\ cold'=[cold EXCEPT ![p]=Max(0,@-now[p])]
             /\ page'=IF owner=p THEN Entry(page.p,page.k,Max(0,page.d-now[p])) ELSE page
             /\ UNCHANGED <<owner,bad,isolationBad>>
Release == /\ owner#0 /\ (~Live(page,owner) \/ BrokenRelease)
           /\ owner'=0 /\ page'=Empty
           /\ UNCHANGED <<now,truth,reserve,cold,bad,isolationBad>>
Next == (\E p \in P: Tick(p) \/ Rebase(p)) \/ Release \/
        (\E ks \in [P -> 0..2]: (\E p \in P: ks[p]#0) /\ Attempt(ks))
TypeOK == /\ now \in [P -> 0..Horizon]
          /\ truth \in [P -> [K -> 0..(Horizon+Cap)]]
          /\ reserve \in [P -> [p:0..2,k:0..2,d:0..(Horizon+Cap)]]
          /\ cold \in [P -> 0..(Horizon+Cap)]
          /\ owner \in 0..2 /\ page \in [p:0..2,k:0..2,d:0..(Horizon+Cap)]
          /\ bad \in BOOLEAN /\ isolationBad \in BOOLEAN
Isolation == /\ ~isolationBad /\ page.p=owner
             /\ \A p \in P: reserve[p].p \in {0,p}
Conservation == /\ ~bad
    /\ \A p \in P: \A k \in K:
        /\ Max(now[p],truth[p][k])<=Max(now[p],Authority(State,p,k))
        /\ truth[p][k]<=now[p]+Cap
==================================================================
