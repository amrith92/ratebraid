-------------------------- MODULE PinnedDenial --------------------------
EXTENDS Naturals
\* Static one-permit bucket. Unit 5, refill 2 per tick. The ghost clock
\* advances on every rejection, even while the concrete ledger is deferred.
CONSTANTS Reuse, SkipDrain, IncludeEnd
Readers == 1..2
Ticks == 0..6
Max(a,b) == IF a > b THEN a ELSE b
Min(a,b) == IF a < b THEN a ELSE b
Wait(c) == (5 - c + 1) \div 2
At(c,d) == Min(5,c+2*d)
VARIABLES origin, credit, cursor, epoch, mode, held, ghost, balance, valid
vars == <<origin,credit,cursor,epoch,mode,held,ghost,balance,valid>>
Idle == <<0,0,0,0>>
Init ==
    /\ origin = 0 /\ credit = 0 /\ cursor = 0 /\ epoch = 1 /\ mode = "open"
    /\ held = [i \in Readers |-> Idle] /\ ghost = 0 /\ balance = 0 /\ valid = TRUE

\* A reader may pause indefinitely after reading the current object and offset.
Read(i) ==
    /\ mode = "open" /\ held[i] = Idle
    /\ held' = [held EXCEPT ![i] = <<epoch,cursor,origin+Wait(credit),origin>>]
    /\ UNCHANGED <<origin,credit,cursor,epoch,mode,ghost,balance,valid>>

\* Failed CAS, abandoned read or a miss returning to the locked path.
Drop(i) ==
    /\ held[i] # Idle
    /\ held' = [held EXCEPT ![i] = Idle]
    /\ UNCHANGED <<origin,credit,cursor,epoch,mode,ghost,balance,valid>>

\* A same-time read can linearize immediately. Advancing CAS must still
\* observe the same certificate and offset. Absolute tick chosen by caller.
Hit(i,t) ==
    LET seen == held[i]
        actual == Max(seen[4]+cursor,t)
        expected == Max(ghost,t)
        after == At(balance,expected-ghost)
    IN  /\ mode = "open" /\ seen # Idle
        /\ (Reuse \/ seen[1] = epoch) /\ seen[2] = cursor
        /\ (actual < seen[3] \/ (IncludeEnd /\ actual = seen[3]))
        /\ valid' = (valid /\ after < 5 /\ seen[3]-actual = Wait(after))
        /\ cursor' = actual-seen[4]
        /\ held' = [held EXCEPT ![i] = Idle]
        /\ ghost' = expected /\ balance' = after
        /\ UNCHANGED <<origin,credit,epoch,mode>>

\* A writer atomically seals the cursor and drains its value under the lock.
Close ==
    /\ mode = "open"
    /\ mode' = "locked"
    /\ origin' = IF SkipDrain THEN origin ELSE origin+cursor
    /\ credit' = IF SkipDrain THEN credit ELSE At(credit,cursor)
    /\ cursor' = 0
    /\ UNCHANGED <<epoch,held,ghost,balance,valid>>

\* Check, optionally commit, and publish a fresh object only on a denial.
\* A failed peer budget can prevent a debit despite sufficient credit.
Locked(t,commit) ==
    LET actual == Max(origin,t)
        expected == Max(ghost,t)
        c == At(credit,actual-origin)
        b == At(balance,expected-ghost)
    IN  /\ mode = "locked" /\ epoch < 4
        /\ origin' = actual /\ ghost' = expected
        /\ credit' = IF commit /\ c = 5 THEN 0 ELSE c
        /\ balance' = IF commit /\ b = 5 THEN 0 ELSE b
        /\ valid' = (valid /\ Wait(c) = Wait(b))
        /\ mode' = IF c < 5 THEN "open" ELSE "locked"
        /\ epoch' = epoch+1 /\ UNCHANGED <<cursor,held>>

Next == Close \/ (\E i \in Readers : Read(i) \/ Drop(i) \/ (\E t \in Ticks : Hit(i,t)))
              \/ (\E t \in Ticks, c \in BOOLEAN : Locked(t,c))
              \/ (epoch = 4 /\ mode = "locked" /\ UNCHANGED vars)
Spec == Init /\ [][Next]_vars
Refinement == valid /\ ghost = origin+cursor /\ balance = At(credit,cursor)
              /\ (mode = "open" => balance < 5)
=============================================================================
