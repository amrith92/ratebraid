import Lean

/-!
Project the locked ledger on any one identity. Values are outstanding debt
after subtracting the common virtual clock, including the fractional part.
The sketch estimate is the minimum of the addressed cells. A collision can
only raise this minimum. A committed spill max-writes every addressed cell.
Refill subtracts from all components, saturating at zero. Clock rebasing
represents the same state. A rejected batch has no effect on debt.

This models the storage protocol, not a verification of JVM instructions.
-/
namespace RatebraidFormal.Storage

structure State where
  exactDebt : Option Nat
  sketch : Nat
  shadow : Nat
  spent : Nat
  refill : Nat

def read (s : State) : Nat := s.exactDebt.getD s.sketch

def Safe (cap : Nat) (s : State) : Prop :=
  s.shadow ≤ read s ∧ s.shadow ≤ cap

/-- The minimum over any nonempty set of addressed rows. -/
def estimate (first : Nat) (rest : List Nat) : Nat :=
  rest.foldr min first

inductive Raised : List Nat → List Nat → Prop
  | nil : Raised [] []
  | cons {a b : Nat} {xs ys : List Nat} : a ≤ b → Raised xs ys → Raised (a :: xs) (b :: ys)

theorem estimateMonotone (a b : Nat) (xs ys : List Nat)
    (h : a ≤ b) (rows : Raised xs ys) :
    estimate a xs ≤ estimate b ys := by
  induction rows with
  | nil => exact h
  | cons head _ ih =>
    simp only [estimate, List.foldr] at ih ⊢
    omega

theorem spillWritesAll (a v : Nat) (xs : List Nat) :
    estimate (max a v) (xs.map (fun x => max x v)) = max (estimate a xs) v := by
  induction xs with
  | nil => rfl
  | cons x xs ih =>
    simp only [estimate, List.map, List.foldr] at ih ⊢
    omega

theorem expireRows (a dt : Nat) (xs : List Nat) :
    estimate (a - dt) (xs.map (fun x => x - dt)) = estimate a xs - dt := by
  induction xs with
  | nil => rfl
  | cons x xs ih =>
    simp only [estimate, List.map, List.foldr] at ih ⊢
    omega

/-- A lost reservation is a spill, using the batch snapshot even if a
    sibling has since raised the sketch. A matching expired entry may
    already have been reused. Record the prepared shadow bound explicitly. -/
inductive Step (cap cost : Nat) : State → State → Prop
  | idle (s : State) : Step cap cost s s
  | age (s : State) (dt : Nat) :
      Step cap cost s ⟨s.exactDebt.map (· - dt), s.sketch - dt,
        s.shadow - dt, s.spent, s.refill + dt⟩
  | evict (s : State) (expired : s.exactDebt = some 0) :
      Step cap cost s {s with exactDebt := none}
  | foreign (s : State) (v : Nat) :
      Step cap cost s {s with sketch := max s.sketch v}
  | admit (s : State) (fit : read s + cost ≤ cap) :
      Step cap cost s ⟨some (read s + cost), s.sketch, s.shadow + cost,
        s.spent + cost, s.refill⟩
  | overflow (s : State) (miss : s.exactDebt = none) (fit : read s + cost ≤ cap) :
      Step cap cost s ⟨none, max s.sketch (read s + cost), s.shadow + cost,
        s.spent + cost, s.refill⟩
  | lost (s : State) (v : Nat) (miss : s.exactDebt = none) (fit : read s + cost ≤ cap) :
      Step cap cost s ⟨none, max (max s.sketch v) (read s + cost),
        s.shadow + cost, s.spent + cost, s.refill⟩
  | replaced (s : State) (v : Nat) (expired : s.exactDebt = some 0)
      (fit : read s + cost ≤ cap) :
      Step cap cost s ⟨none, max (max s.sketch v) (read s + cost),
        s.shadow + cost, s.spent + cost, s.refill⟩

theorem initial (cap : Nat) : Safe cap ⟨none, 0, 0, 0, 0⟩ :=
  ⟨Nat.le_refl _, Nat.zero_le _⟩

theorem emptyGrant (cap : Nat) (occupied : Bool) :
    Safe cap ⟨if occupied then some cap else none, cap, cap, 0, 0⟩ := by
  cases occupied <;> simp [Safe, read]

theorem admissible {cap cost : Nat} {s : State}
    (inv : Safe cap s) (fit : read s + cost ≤ cap) :
    s.shadow + cost ≤ cap := by
  have h := inv.1
  omega

theorem preserves {cap cost : Nat} {s t : State}
    (step : Step cap cost s t) (inv : Safe cap s) : Safe cap t := by
  obtain ⟨h, hc⟩ := inv
  cases step with
  | idle => exact ⟨h, hc⟩
  | age dt =>
    cases he : s.exactDebt <;> simp [Safe, read, he] at h ⊢ <;> omega
  | evict expired =>
    simp [Safe, read, expired] at h ⊢ <;> omega
  | foreign v =>
    cases he : s.exactDebt <;> simp [Safe, read, he] at h ⊢ <;> omega
  | admit fit | overflow _ fit | lost _ _ fit | replaced _ _ fit =>
    simp only [Safe, read, Option.getD] at h fit ⊢
    omega

theorem work {cap cost : Nat} {s t : State} (step : Step cap cost s t) :
    t.spent + s.shadow + s.refill ≤ s.spent + t.shadow + t.refill := by
  cases step <;> (try simp only) <;> omega

inductive Trace (cap cost : Nat) : State → State → Prop
  | nil (s : State) : Trace cap cost s s
  | more {s t u : State} : Step cap cost s t → Trace cap cost t u → Trace cap cost s u

/-- Arbitrary interval, any number and order of storage transitions. -/
theorem conservation {cap cost : Nat} {s t : State}
    (steps : Trace cap cost s t) (inv : Safe cap s) :
    Safe cap t ∧ t.spent + s.shadow + s.refill ≤ s.spent + t.shadow + t.refill := by
  induction steps with
  | nil => exact ⟨inv, Nat.le_refl _⟩
  | more step _ ih =>
    obtain ⟨final, bound⟩ := ih (preserves step inv)
    have one := work step
    exact ⟨final, by omega⟩

theorem envelope {cap cost : Nat} {s t : State}
    (steps : Trace cap cost s t) (inv : Safe cap s) :
    t.spent - s.spent ≤ cap - s.shadow + (t.refill - s.refill) := by
  obtain ⟨⟨_, hc⟩, bound⟩ := conservation steps inv
  omega


/-- Effective projected debts include the common empty-grant floor. A change
    of grant discards all unused credit. Totals are ghost variables and
    survive the transition. The new cap may be larger or smaller. -/
def restart (s : State) (cap : Nat) : State :=
  ⟨s.exactDebt.map (fun _ => cap), cap, cap, s.spent, s.refill⟩

theorem restartSafe (s : State) (cap : Nat) : Safe cap (restart s cap) := by
  cases h : s.exactDebt <;> simp [Safe, read, restart, h]

inductive History : Nat → State → Nat → State → Prop
  | nil (cap : Nat) (s : State) : History cap s cap s
  | more {a b cost : Nat} {s t u : State} :
      History a s b t → Step b cost t u → History a s b u
  | change {a b : Nat} {s t : State} (c : Nat) :
      History a s b t → History a s c (restart t c)

/-- Work plus ending available credit cannot exceed starting credit plus
    earned refill, even across any finite sequence of empty grant changes. -/
theorem acrossGrants {a b : Nat} {s t : State}
    (history : History a s b t) (inv : Safe a s) :
    Safe b t ∧ t.spent + (b - t.shadow) + s.refill ≤
        s.spent + (a - s.shadow) + t.refill := by
  induction history with
  | nil => exact ⟨inv, by omega⟩
  | more _ step ih =>
    obtain ⟨safe, prior⟩ := ih inv
    have next := preserves step safe
    have localWork := work step
    have hc := safe.2
    have hn := next.2
    exact ⟨next, by omega⟩
  | change c _ ih =>
    obtain ⟨_, prior⟩ := ih inv
    refine ⟨restartSafe _ _, ?_⟩
    simp only [restart]
    omega

/-- Translate a virtual deadline and the current clock by the same
    amount in the smallest units. No permit is minted by rebasing. -/
theorem rebase (deadline now origin : Nat) (h : origin ≤ now) :
    deadline - origin - (now - origin) = deadline - now := by
  omega

end RatebraidFormal.Storage
#print axioms RatebraidFormal.Storage.estimateMonotone
#print axioms RatebraidFormal.Storage.spillWritesAll
#print axioms RatebraidFormal.Storage.expireRows
#print axioms RatebraidFormal.Storage.initial
#print axioms RatebraidFormal.Storage.emptyGrant
#print axioms RatebraidFormal.Storage.admissible
#print axioms RatebraidFormal.Storage.preserves
#print axioms RatebraidFormal.Storage.work
#print axioms RatebraidFormal.Storage.conservation
#print axioms RatebraidFormal.Storage.envelope
#print axioms RatebraidFormal.Storage.restartSafe
#print axioms RatebraidFormal.Storage.acrossGrants
#print axioms RatebraidFormal.Storage.rebase
