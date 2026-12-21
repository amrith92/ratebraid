----------------------- MODULE CombiningSweep -----------------------
EXTENDS Integers, FiniteSets
CONSTANTS Stale, Early, Rescan
\* Three concurrent callers, one reused batch (1 then 4), two slots.
\* Operation ids are ghost generations. A peek never gives access to a
\* descriptor. An exchange takes whatever generation occupies the slot.
Ops == 1..4
Slots == 1..2
Key(i) == IF i \in {1, 2} THEN 1 ELSE 2
Budgets == 0..2
InitCredit == [b \in Budgets |-> IF b = 0 THEN 3 ELSE 2]
VARIABLES pc, slots, root, pos, peek, work, held, spent, granted, decided, singles, visits
vars == <<pc, slots, root, pos, peek, work, held, spent, granted, decided, singles, visits>>
Init ==
    /\ pc = [i \in Ops |-> "new"] /\ slots = [s \in Slots |-> 0]
    /\ root = 0 /\ pos = 0 /\ peek = 0 /\ work = 0 /\ held = 0
    /\ spent = [b \in Budgets |-> 0] /\ granted = {} /\ decided = {}
    /\ singles = {} /\ visits = 0
CanStart(i) == pc[i] = "new" /\ (i # 4 \/ pc[1] = "done")
Publish(i,s) ==
    /\ CanStart(i) /\ root # 0 /\ slots[s] = 0
    /\ slots' = [slots EXCEPT ![s] = i] /\ pc' = [pc EXCEPT ![i] = "sent"]
    /\ UNCHANGED <<root,pos,peek,work,held,spent,granted,decided,singles,visits>>
Withdraw(s) ==
    /\ slots[s] # 0 /\ pc' = [pc EXCEPT ![slots[s]] = "direct"]
    /\ slots' = [slots EXCEPT ![s] = 0]
    /\ UNCHANGED <<root,pos,peek,work,held,spent,granted,decided,singles,visits>>
Acquire(i) ==
    /\ root = 0 /\ (CanStart(i) \/ pc[i] = "direct")
    /\ root' = i /\ work' = i /\ held' = Key(i) /\ pc' = [pc EXCEPT ![i] = "check"]
    /\ UNCHANGED <<slots,pos,peek,spent,granted,decided,singles,visits>>
Look ==
    /\ pos \in Slots /\ work = 0 /\ peek = 0
    /\ peek' = slots[pos] /\ pos' = IF slots[pos] = 0 THEN pos+1 ELSE pos
    /\ UNCHANGED <<pc,slots,root,work,held,spent,granted,decided,singles,visits>>
Take ==
    /\ peek # 0 /\ work' = IF Stale THEN peek ELSE slots[pos]
    /\ slots' = [slots EXCEPT ![pos] = 0] /\ peek' = 0
    /\ pos' = IF work' = 0 THEN pos+1 ELSE pos
    /\ pc' = IF work' = 0 THEN pc ELSE [pc EXCEPT ![work'] = "claimed"]
    /\ UNCHANGED <<root,held,spent,granted,decided,singles,visits>>
TryKey(ok) ==
    /\ work # 0 /\ pc[work] = "claimed"
    /\ pc' = [pc EXCEPT ![work] = IF ok THEN "check" ELSE "direct"]
    /\ held' = IF ok THEN Key(work) ELSE 0
    /\ pos' = (IF ok THEN pos ELSE pos+1) /\ work' = IF ok THEN work ELSE 0
    /\ UNCHANGED <<slots,root,peek,spent,granted,decided,singles,visits>>
Decide ==
    /\ work # 0 /\ pc[work] = "check"
    /\ LET yes == spent[0] < InitCredit[0] /\ spent[held] < InitCredit[held] IN
       /\ granted' = IF yes THEN granted \cup {work} ELSE granted
       /\ spent' = IF yes THEN [spent EXCEPT ![0] = @+1] ELSE spent
       /\ pc' = [pc EXCEPT ![work] = IF ~yes THEN "complete" ELSE
                                  IF Early THEN "reply" ELSE "write"]
    /\ visits' = visits+1 /\ decided' = decided \cup {work}
    /\ UNCHANGED <<slots,root,pos,peek,work,held,singles>>
WriteKey ==
    /\ work # 0 /\ pc[work] = "write"
    /\ spent' = [spent EXCEPT ![held] = @+1] /\ pc' = [pc EXCEPT ![work] = "complete"]
    /\ UNCHANGED <<slots,root,pos,peek,work,held,granted,decided,singles,visits>>
Finish ==
    /\ work # 0 /\ pc[work] = "complete"
    /\ pc' = [pc EXCEPT ![work] = IF work = root THEN "owner" ELSE "reply"]
    /\ work' = 0 /\ held' = 0 /\ pos' = IF Rescan THEN 1 ELSE pos+1
    /\ UNCHANGED <<slots,root,peek,spent,granted,decided,singles,visits>>
Release ==
    /\ pos = 3 /\ pc' = [pc EXCEPT ![root] = "reply"]
    /\ root' = 0 /\ pos' = 0 /\ visits' = 0
    /\ UNCHANGED <<slots,peek,work,held,spent,granted,decided,singles>>
Observe(i) ==
    /\ pc[i] = "reply" /\ pc' = [pc EXCEPT ![i] = "done"]
    /\ UNCHANGED <<slots,root,pos,peek,work,held,spent,granted,decided,singles,visits>>
Single(b) ==
    /\ b \notin singles /\ spent[b] < InitCredit[b]
    /\ IF b = 0 THEN root = 0 ELSE b # held
    /\ spent' = [spent EXCEPT ![b] = @+1] /\ singles' = singles \cup {b}
    /\ UNCHANGED <<pc,slots,root,pos,peek,work,held,granted,decided,visits>>
Next == Look \/ Take \/ TryKey(TRUE) \/ TryKey(FALSE) \/ Decide \/ WriteKey \/ Finish \/ Release
    \/ (\E i \in Ops : Acquire(i) \/ Observe(i) \/ (\E s \in Slots : Publish(i,s)))
    \/ (\E s \in Slots : Withdraw(s)) \/ (\E b \in Budgets : Single(b))
    \/ ((\A i \in Ops : pc[i] = "done") /\ UNCHANGED vars)
Ownership ==
    /\ \A i \in Ops : (pc[i] = "sent") <=> (\E s \in Slots : slots[s] = i)
    /\ \A i \in Ops : (work = i) <=> (pc[i] \in {"claimed","check","write","complete"})
    /\ \A i \in Ops : (i \in decided) <=> (pc[i] \in {"write","complete","owner","reply","done"})
    /\ slots[1] = 0 \/ slots[1] # slots[2]
    /\ pc[4] = "new" \/ pc[1] = "done"
Atomic ==
    /\ granted \subseteq decided
    /\ \A i \in Ops : pc[i] = "write" => (root # 0 /\ held = Key(i) /\ work = i /\ i \in granted)
    /\ \A b \in Budgets :
        LET due == {i \in granted : Key(i) = b /\ pc[i] = "write"}
            charges == {i \in granted : b = 0 \/ b = Key(i)}
        IN /\ spent[b] + Cardinality(due) = Cardinality(charges) + Cardinality(singles \cap {b})
           /\ spent[b] + Cardinality(due) \in 0..InitCredit[b]
Bound == visits \in 0..3
Spec == Init /\ [][Next]_vars
=====================================================================
