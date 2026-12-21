-------------------------- MODULE Segments --------------------------
EXTENDS Naturals, Sequences, FiniteSets
CONSTANT DropMove, Steal
P == 1..2
K == 1..3
Pages == 1..2
Ids == P \X K
Empty == <<0,0>>
VARIABLES dir, n, mem, live, cold
vars == <<dir,n,mem,live,cold>>
Init == /\ dir = [p \in P |-> <<>>] /\ n = [p \in P |-> 0]
        /\ mem = [a \in 1..4 |-> Empty] /\ live = {} /\ cold = {}
Addr(d,i) == 2*(d[1 + ((i-1) \div 2)] - 1) + 1 + ((i-1) % 2)
Records(p) == {mem[Addr(dir[p],i)] : i \in 1..n[p]}
Used == UNION {{dir[p][j] : j \in 1..Len(dir[p])} : p \in P}
Free == Pages \ Used
Grant(p,k) ==
    LET id == <<p,k>> IN
    /\ id \notin live
    /\ live' = live \cup {id}
    /\ IF id \in Records(p)
       THEN UNCHANGED <<dir,n,mem,cold>>
       ELSE IF n[p] % 2 = 0 /\ Free = {}
       THEN /\ cold' = cold \cup {id} /\ UNCHANGED <<dir,n,mem>>
       ELSE /\ \E page \in (IF Steal THEN Pages ELSE Free \cup {0}):
                 LET d == IF n[p] % 2 = 0 THEN Append(dir[p],page) ELSE dir[p] IN
                 /\ n[p] % 2 # 0 \/ page # 0
                 /\ dir' = [dir EXCEPT ![p] = d]
                 /\ n' = [n EXCEPT ![p] = @ + 1]
                 /\ mem' = [mem EXCEPT ![Addr(d,n[p]+1)] = id]
            /\ UNCHANGED cold
Expire(id) ==
    /\ live' = live \ {id} /\ cold' = cold \ {id}
    /\ UNCHANGED <<dir,n,mem>>
Compact(p,i) ==
    LET hole == Addr(dir[p],i)
        tail == Addr(dir[p],n[p])
        copied == IF DropMove THEN mem ELSE [mem EXCEPT ![hole] = mem[tail]] IN
    /\ mem[hole] \notin live
    /\ mem' = [copied EXCEPT ![tail] = Empty]
    /\ n' = [n EXCEPT ![p] = @ - 1]
    /\ dir' = IF n[p] % 2 = 1
              THEN [dir EXCEPT ![p] = SubSeq(@,1,Len(@)-1)] ELSE dir
    /\ UNCHANGED <<live,cold>>
Next == \/ \E p \in P,k \in K: Grant(p,k)
        \/ \E id \in live: Expire(id)
        \/ \E p \in P: \E i \in 1..n[p]: Compact(p,i)
Isolation == /\ Cardinality(Used) = Len(dir[1])+Len(dir[2])
             /\ \A p \in P: Records(p) \subseteq ({p} \X K)
             /\ \A a \in Free: mem[2*a] = Empty /\ mem[2*a-1] = Empty
Packed == \A p \in P: /\ Len(dir[p]) = (n[p]+1) \div 2
                      /\ Cardinality(Records(p)) = n[p]
Conservation == live \subseteq (Records(1) \cup Records(2) \cup cold)
=====================================================================
