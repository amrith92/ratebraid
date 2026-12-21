-------------------------- MODULE AdaptivePages ---------------------------
EXTENDS Integers, FiniteSets
CONSTANTS SkipDebit, PublishDirty, UseStaleHint
Pages == 1..3
Policies == 1..2
Owners == Policies \X (1..2)
Cap == 2

VARIABLES held, free, remaining, dirty, live, hinted
vars == <<held, free, remaining, dirty, live, hinted>>
HeldBy(p) == UNION {held[o] : o \in {s \in Owners : s[1] = p}}
Init ==
    /\ held = [o \in Owners |-> {}]
    /\ free = Pages
    /\ remaining = [p \in Policies |-> Cap]
    /\ live = {}
    /\ dirty = {}
    /\ hinted = {}
Hint(o) ==
    /\ remaining[o[1]] > 0
    /\ hinted' = hinted \cup {o}
    /\ UNCHANGED <<held, free, remaining, dirty, live>>

\* Borrow and first write are combined. Only the owner accesses a held page.
Borrow(o, a) ==
    /\ o \in hinted /\ a \in free
    /\ UseStaleHint \/ remaining[o[1]] > 0
    /\ free' = free \ {a}
    /\ held' = [held EXCEPT ![o] = @ \cup {a}]
    /\ remaining' = IF SkipDebit THEN remaining
                     ELSE [remaining EXCEPT ![o[1]] = @ - 1]
    /\ dirty' = dirty \cup {a}
    /\ live' = live \cup {a}
    /\ hinted' = hinted \ {o}
Recover(a) ==
    /\ a \in live
    /\ live' = live \ {a}
    /\ UNCHANGED <<held, free, remaining, dirty, hinted>>
Clear(a) ==
    /\ a \in dirty \ live
    /\ dirty' = dirty \ {a}
    /\ UNCHANGED <<held, free, remaining, live, hinted>>
Release(o, a) ==
    /\ a \in held[o] \ live
    /\ PublishDirty \/ a \notin dirty
    /\ held' = [held EXCEPT ![o] = @ \ {a}]
    /\ free' = free \cup {a}
    /\ remaining' = [remaining EXCEPT ![o[1]] = @ + 1]
    /\ UNCHANGED <<dirty, live, hinted>>
Next ==
    \/ \E o \in Owners : Hint(o)
    \/ \E a \in Pages : Recover(a) \/ Clear(a)
    \/ \E o \in Owners, a \in Pages : Borrow(o,a) \/ Release(o,a)
Budget == \A p \in Policies :
    /\ remaining[p] \in 0..Cap
    /\ remaining[p] + Cardinality(HeldBy(p)) = Cap
Ownership == \A a \in Pages :
    Cardinality({o \in Owners : a \in held[o]}) = (IF a \in free THEN 0 ELSE 1)
Cleared == live \subseteq dirty /\ dirty \subseteq (Pages \ free)
=============================================================================
