----------------------------- MODULE Pipeline -----------------------------
EXTENDS Naturals, FiniteSets
CONSTANT Fault
Groups == 0..1
Keys == 1..4
Slots == 0..3
VARIABLES cells, due, head, cache, epoch, owed, req, saved, unsafe
vars == <<cells, due, head, cache, epoch, owed, req, saved, unsafe>>
Index(g) == 2*g + head[g]
Following(g) == 2*g + 1 - head[g]
Encode(t,e) == <<t,e>>
Free == {g \in Groups : cache[g][1] = 0}
Seen(g) == \E j \in {Index(g),Following(g)} : cells[j] = req /\ due[j] > 0
Init ==
    /\ cells = [i \in Slots |-> 0] /\ due = [i \in Slots |-> 0]
    /\ head = [g \in Groups |-> 0] /\ epoch = [g \in Groups |-> 0]
    /\ cache = [g \in Groups |-> Encode(0,0)]
    /\ owed = {} /\ req = 0 /\ saved = <<0,0>> /\ unsafe = FALSE
Tick ==
    /\ req = 0
    /\ due' = [i \in Slots |-> IF due[i] = 0 THEN 0 ELSE due[i]-1]
    /\ cells' = [i \in Slots |-> IF due'[i] = 0 THEN 0 ELSE cells[i]]
    /\ owed' = {cells[i] : i \in {j \in Slots : due[j] > 1}}
    /\ cache' = [g \in Groups |-> Encode(due'[Index(g)],epoch[g])]
    /\ UNCHANGED <<head,epoch,req,saved,unsafe>>
Read(k) ==
    /\ req = 0 /\ req' = k
    /\ saved' = Encode(due[Following(0)],epoch[0])
    /\ UNCHANGED <<cells,due,head,cache,epoch,owed,unsafe>>
Busy == Seen(0) \/ (Fault # "authorize" /\ Seen(1))
Deny ==
    /\ req # 0 /\ (Busy \/ Free = {})
    /\ req' = 0 /\ saved' = <<0,0>>
    /\ UNCHANGED <<cells,due,head,cache,epoch,owed,unsafe>>
Commit(g,sweep) ==
    /\ req # 0 /\ ~Busy /\ g \in Free
    /\ LET i == Index(g)
           j == Following(g)
           e == IF sweep THEN 1-epoch[g] ELSE epoch[g]
           chosen == IF g = 0 \/ Fault = "winner" THEN saved
                     ELSE Encode(due[j],epoch[g])
           value == IF sweep /\ Fault # "sweep" THEN Encode(due[j],e)
                    ELSE chosen
       IN /\ cells' = [n \in Slots |-> IF n = i THEN req ELSE
                       IF n = j /\ Fault = "alias" THEN 0 ELSE cells[n]]
          /\ due' = [due EXCEPT ![i] = 2]
          /\ head' = [head EXCEPT ![g] = 1-@]
          /\ epoch' = [epoch EXCEPT ![g] = e]
          /\ cache' = [cache EXCEPT ![g] = value]
          /\ owed' = owed \cup {req}
          /\ unsafe' = (unsafe \/ req \in owed \/ due[i] > 0)
    /\ req' = 0 /\ saved' = <<0,0>>
Next == Tick \/ (\E k \in Keys : Read(k)) \/ Deny
        \/ (\E g \in Groups, sweep \in BOOLEAN : Commit(g,sweep))
Spec == Init /\ [][Next]_vars
Conservation == ~unsafe /\ owed = {cells[i] : i \in {j \in Slots : due[j] > 0}}
ExactHead == \A g \in Groups : cache[g] = Encode(due[Index(g)],epoch[g])
=============================================================================
