import Std

/- Each prepared probe belongs to one key in one locked stripe, with the
   same joined timestamp for preparation and commit. The slot denotes the
   location selected by a full search at that time, including an expired
   shared link that would be refreshed in place. -/
namespace Prepared

inductive Lookup where
  | absent
  | expiredShared (slot : Nat)
  | hit (slot : Nat)
deriving DecidableEq

def full : Lookup → Option Nat
  | .absent => none
  | .hit slot | .expiredShared slot => some slot

def fast (stamp version : Nat) (old current : Lookup) : Option Nat :=
  if stamp = version then
    match old with
    | .absent => none
    | .hit slot => some slot
    | .expiredShared _ => full current
  else full current

/- Version is compared by equality of all 64 bits, including across signed
   wraparound. Each sibling invalidates at most once in a single commit.
   No transaction can contain 2^64 intervening writes. -/
theorem noAlias (start edits : Nat) (bounded : edits < 2^64)
    (same : start % (2^64) = (start + edits) % (2^64)) : edits = 0 := by
  omega

theorem sameSlot (start edits : Nat) (old current : Lookup)
    (bounded : edits < 2^64) (tracked : edits = 0 → old = current) :
    fast (start % (2^64)) ((start + edits) % (2^64)) old current = full current := by
  unfold fast
  split
  · rename_i h
    rw [tracked (noAlias start edits bounded h)]
    cases current <;> rfl
  · rfl

/- The write operation includes fallback when no reusable position exists.
   A failed global probe never publishes a candidate. -/
theorem sameTransaction {State : Type} (initial : State) (ready : Bool)
    (publish : Option Nat → State) (start edits : Nat) (old current : Lookup)
    (bounded : edits < 2^64) (tracked : edits = 0 → old = current) :
    (if ready then publish (fast (start % (2^64)) ((start + edits) % (2^64)) old current)
     else initial) = (if ready then publish (full current) else initial) := by
  rw [sameSlot start edits old current bounded tracked]

/- At a page boundary the allocator must transfer one free page. With
   zero available pages no successful append can occur at this snapshot.
   The same shortcut is invalid for a page with remaining space. -/
theorem emptyPool (atBoundary : Bool) (free : Nat) (chainFits : Bool)
    (empty : free = 0) :
    (chainFits && (!atBoundary || decide (0 < free))) =
    (if atBoundary then false else chainFits) := by
  cases atBoundary <;> simp [empty]

#print axioms noAlias
#print axioms sameSlot
#print axioms sameTransaction
#print axioms emptyPool

end Prepared
