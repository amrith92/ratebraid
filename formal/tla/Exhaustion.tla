---------------------------- MODULE Exhaustion ----------------------------
EXTENDS Integers
CONSTANTS IncludeEnd, SkipPeer, DropResidue
\* Two cells, one paired caller and one peer. A nano-unit has two
\* subunits here. The fractional part cannot be loaned or spent.
VARIABLES initial, now, cells, stage, anchor, seen, held, until, read, account, grants, peer
vars == <<initial, now, cells, stage, anchor, seen, held, until, read, account, grants, peer>>
Unit == 6
Whole(x) == x - (x % 2)
Count(x) == IF DropResidue THEN Whole(x) ELSE x
Init ==
    /\ now = 0 /\ cells \in [1..2 -> 0..6]
    /\ initial = cells[1]+cells[2]
    /\ stage = "idle" /\ anchor = 0 /\ seen = 0 /\ held = 0
    /\ until = 0 /\ read = 0 /\ account = 2 /\ grants = 0 /\ peer = 0
Tick ==
    /\ now < 4 /\ now' = now + 1
    /\ cells' = [i \in 1..2 |-> cells[i]+1]
    /\ UNCHANGED <<initial, stage, anchor, seen, held, until, read, account, grants, peer>>
PeerSpend ==
    /\ cells[2] >= Unit
    /\ cells' = [cells EXCEPT ![2] = @ - Unit] /\ peer' = peer + 1
    /\ UNCHANGED <<initial, now, stage, anchor, seen, held, until, read, account, grants>>
Start ==
    /\ stage = "idle" /\ now >= until
    /\ stage' = "scan" /\ anchor' = now /\ seen' = Count(cells[1])
    /\ UNCHANGED <<initial, now, cells, held, until, read, account, grants, peer>>
Reserve ==
    /\ stage = "scan" /\ stage' = "decide"
    /\ seen' = seen + (IF SkipPeer THEN 0 ELSE Count(cells[2]))
    /\ held' = Whole(cells[2])
    /\ cells' = [cells EXCEPT ![2] = @ - held']
    /\ UNCHANGED <<initial, now, anchor, until, read, account, grants, peer>>
Finish ==
    /\ stage = "decide" /\ stage' = "idle"
    /\ LET accept == account > 0 /\ Whole(cells[1])+held >= Unit
           take == IF accept THEN Unit ELSE 0
           debt == Unit + take - seen
       IN /\ until' = IF debt > 0 THEN anchor + (debt+1) \div 2 ELSE until
          /\ cells' = IF accept THEN <<cells[1]+held-take,cells[2]>>
                      ELSE <<cells[1],cells[2]+held>>
          /\ account' = IF accept THEN account-1 ELSE account
          /\ grants' = IF accept THEN grants+1 ELSE grants
    /\ held' = 0
    /\ UNCHANGED <<initial, now, anchor, seen, read, peer>>
\* A reader can retain any sampled deadline across other transitions.
ReadDeadline ==
    /\ read' = until
    /\ UNCHANGED <<initial, now, cells, stage, anchor, seen, held, until, account, grants, peer>>
Next == Tick \/ Start \/ Reserve \/ Finish \/ PeerSpend \/ ReadDeadline \/ UNCHANGED vars
Spec == Init /\ [][Next]_vars
Safe == ((read > now) \/ (IncludeEnd /\ read > 0 /\ read = now)) =>
           cells[1]+cells[2]+held < Unit
Atomic == account + grants = 2 /\ account >= 0
Conservation == cells[1]+cells[2]+held+(grants+peer)*Unit = initial+2*now
=============================================================================
