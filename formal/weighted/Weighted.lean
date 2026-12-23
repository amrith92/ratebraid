import Std

/- Global accounting projection. Each coordinate aggregates the same budget over
   all homes. In-flight means irrevocably exported and not yet imported. -/
namespace Weighted

variable {B : Type}
structure State (B : Type) where
  issued : B → Nat
  free : B → Nat
  held : B → Nat
  spent : B → Nat
  flight : B → Nat

def Safe (s : State B) : Prop :=
  ∀ b, s.free b + s.held b + s.spent b + s.flight b = s.issued b

def Fits (x w : B → Nat) : Prop := ∀ b, w b ≤ x b
def add (x w : B → Nat) : B → Nat := fun b => x b + w b
def sub (x w : B → Nat) : B → Nat := fun b => x b - w b

def reserve (s : State B) (w : B → Nat) : State B :=
  {s with free := sub s.free w, held := add s.held w}

def send (s : State B) (w : B → Nat) : State B :=
  {s with free := sub s.free w, flight := add s.flight w}

/- A local check implies a global bound. Failure on any coordinate leaves the
   entire vector unchanged. Local rights are included in aggregate free. -/
def attempt (s : State B) (localFree w : B → Nat) [Decidable (Fits localFree w)] : State B :=
  if Fits localFree w then reserve s w else s

theorem declineAtomic (s : State B) (localFree w : B → Nat)
    [Decidable (Fits localFree w)] (h : ∃ b, localFree b < w b) :
    attempt s localFree w = s := by
  obtain ⟨b, hb⟩ := h
  exact if_neg (fun fits => Nat.not_le_of_lt hb (fits b))

theorem acceptAtomic (s : State B) (localFree w : B → Nat)
    [Decidable (Fits localFree w)] (h : Fits localFree w) :
    ∀ b, (attempt s localFree w).free b = s.free b - w b ∧
         (attempt s localFree w).held b = s.held b + w b := by
  simp [attempt, h, reserve, add, sub]

/- A receipt carries the entire reserved vector. A final measurement must be
   bounded by that particular receipt, not just by total outstanding holds. -/
def settle (s : State B) (limit actual : B → Nat) : State B :=
  {s with free := add s.free (sub limit actual),
          held := sub s.held limit, spent := add s.spent actual}

def finalize (s : State B) (limit actual : B → Nat) (openReceipt : Bool)
    [Decidable (Fits limit actual)] : State B :=
  if openReceipt then (if Fits limit actual then settle s limit actual else s) else s

theorem replayUnchanged (s : State B) (limit actual : B → Nat)
    [Decidable (Fits limit actual)] : finalize s limit actual false = s := by
  rfl

theorem overrunAtomic (s : State B) (limit actual : B → Nat)
    [Decidable (Fits limit actual)] (bad : ∃ b, limit b < actual b) :
    finalize s limit actual true = s := by
  obtain ⟨b, hb⟩ := bad
  have h : ¬Fits limit actual := fun ok => Nat.not_le_of_lt hb (ok b)
  simp [finalize, h]

theorem settlementAtomic (s : State B) (limit actual : B → Nat)
    [Decidable (Fits limit actual)] (reserved : Fits s.held limit) (within : Fits limit actual) :
    ∀ b, let t := finalize s limit actual true
         t.free b + actual b = s.free b + limit b ∧
         t.held b + limit b = s.held b ∧ t.spent b = s.spent b + actual b := by
  intro b
  simp [finalize, within, settle, add, sub]
  specialize reserved b
  specialize within b
  omega

/- No prediction assumption. Any proposed vector satisfying the local guard
   preserves the donor floor and cannot export held or in-flight rights. -/
theorem guardedExport (s : State B) (localFree floor offer : B → Nat)
    (owned : Fits s.free localFree) (guarded : Fits localFree (add floor offer)) :
    Fits s.free offer ∧ Fits (sub localFree offer) floor := by
  constructor <;> intro b <;> specialize owned b <;> specialize guarded b <;>
    simp only [add, sub] at * <;> omega

/- Successful transitions require the actual local rights, outstanding hold
   or unique message. Those protocol preconditions imply the weaker aggregate
   bounds below. The finite protocol model tests the receipt and fence guards. -/
inductive Step : State B → State B → Prop
  | hold (s : State B) (w : B → Nat) (ok : Fits s.free w) : Step s (reserve s w)
  | commit (s : State B) (w : B → Nat) (ok : Fits s.held w) :
      Step s {s with held := sub s.held w, spent := add s.spent w}
  | release (s : State B) (w : B → Nat) (ok : Fits s.held w) :
      Step s {s with held := sub s.held w, free := add s.free w}
  | measured (s : State B) (limit actual : B → Nat)
      (reserved : Fits s.held limit) (within : Fits limit actual) : Step s (settle s limit actual)
  | exportRights (s : State B) (w : B → Nat) (ok : Fits s.free w) : Step s (send s w)
  | importRights (s : State B) (w : B → Nat) (ok : Fits s.flight w) :
      Step s {s with flight := sub s.flight w, free := add s.free w}
  | grant (s : State B) (w : B → Nat) :
      Step s {s with issued := add s.issued w, free := add s.free w}
  | unchanged (s : State B) : Step s s

theorem preserves {s t : State B} (safe : Safe s) (step : Step s t) : Safe t := by
  intro b
  specialize safe b
  cases step
  case measured limit actual reserved within =>
    specialize reserved b
    specialize within b
    simp only [settle, add, sub]
    omega
  all_goals (try simp only [reserve, send, sub, add]) <;>
    try assumption
  all_goals
    try solve | omega
  all_goals
    rename_i ok
    specialize ok b
    omega

inductive Reachable : State B → Prop
  | initial (x : B → Nat) : Reachable ⟨x, x, fun _ => 0, fun _ => 0, fun _ => 0⟩
  | next {s t : State B} (past : Reachable s) (action : Step s t) : Reachable t

theorem conservation {s : State B} (history : Reachable s) : Safe s := by
  induction history with
  | initial => intro b; rfl
  | next _ action ih => exact preserves ih action

theorem exposureBound {s : State B} (history : Reachable s) (b : B) :
    s.spent b + s.held b ≤ s.issued b := by
  have equality := conservation history b
  omega

#print axioms declineAtomic
#print axioms acceptAtomic
#print axioms replayUnchanged
#print axioms overrunAtomic
#print axioms settlementAtomic
#print axioms guardedExport
#print axioms conservation
#print axioms exposureBound
end Weighted
