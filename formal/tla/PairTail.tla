----------------------------- MODULE PairTail -----------------------------
EXTENDS Naturals, FiniteSets
CONSTANTS EarlyKey, SkipSpill, LoseCount, LiveSweep
\* One serial guard, two key guards, one shared slot, one permit per key
\* per interval. A key can refill once. Another owner may run during Finish.
K == 1..2
VARIABLES owner, pending, route, paid, counted, page, spill, epoch, denied
vars == <<owner,pending,route,paid,counted,page,spill,epoch,denied>>
Init ==
  /\ owner = 0 /\ pending = {} /\ route = 3
  /\ paid = [i \in K |-> 0] /\ counted = paid
  /\ page = 0 /\ spill = {} /\ epoch = paid /\ denied = {}
Debt(i) == paid[i] > epoch[i]
Acquire(i) ==
  /\ owner = 0 /\ (EarlyKey \/ i \notin pending)
  /\ owner' = i
  /\ UNCHANGED <<pending,route,paid,counted,page,spill,epoch,denied>>
Decide(i) ==
  /\ owner = i /\ owner' = 0
  /\ IF route > 0 /\ page # i /\ i \notin spill
     THEN /\ route' = route - 1 /\ paid' = [paid EXCEPT ![i] = @ + 1]
          /\ page' = IF page = 0 THEN i ELSE page
          /\ spill' = IF page # 0 /\ ~SkipSpill THEN spill \cup {i} ELSE spill
          /\ pending' = pending \cup {i}
          /\ UNCHANGED denied
     ELSE /\ denied' = denied \cup {i}
          /\ UNCHANGED <<route,paid,page,spill,pending>>
  /\ UNCHANGED <<counted,epoch>>
Finish(i) ==
  /\ i \in pending /\ pending' = pending \ {i}
  /\ counted' = IF LoseCount THEN counted ELSE [counted EXCEPT ![i] = @ + 1]
  /\ page' = IF page = i /\ (LiveSweep \/ ~Debt(i)) THEN 0 ELSE page
  /\ UNCHANGED <<owner,route,paid,spill,epoch,denied>>
\* Time can advance without a sweep. An expired record can still deny.
Tick(i) ==
  /\ owner # i /\ i \notin pending /\ epoch[i] = 0 /\ paid[i] = 1
  /\ epoch' = [epoch EXCEPT ![i] = 1]
  /\ UNCHANGED <<owner,pending,route,paid,counted,page,spill,denied>>
Sweep(i) ==
  /\ owner # i /\ i \notin pending /\ ~Debt(i)
  /\ page' = IF page = i THEN 0 ELSE page
  /\ spill' = spill \ {i}
  /\ UNCHANGED <<owner,pending,route,paid,counted,epoch,denied>>
Next == \E i \in K : Acquire(i) \/ Decide(i) \/ Finish(i) \/ Tick(i) \/ Sweep(i)
Exclusive == owner \notin pending
Joint == route + paid[1] + paid[2] = 3 /\ (\A i \in K : paid[i] <= epoch[i] + 1)
Stored == \A i \in K : Debt(i) => (page = i \/ i \in spill)
Counts == \A i \in K : counted[i] + (IF i \in pending THEN 1 ELSE 0) = paid[i]
=============================================================================
