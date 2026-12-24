import Weighted

namespace Hybrid
open Weighted
variable {B : Type}

/-- A miss asks for a vector of deficits. Both the home and the donor
    exclude held and in-flight capacity from their free balances. -/
def gap (home w : B → Nat) : B → Nat := sub w home

theorem fundable (home donor w : B → Nat) :
    Fits donor (gap home w) ↔ Fits (add home donor) w := by
  simp only [Fits, gap, sub, add]
  constructor <;> intro h b <;> specialize h b <;> omega

/-- A batch may also move surplus. The combined residual is exactly
    the residual of a single pooled reservation if the snapshot is stable. -/
theorem funded (home donor w offer : B → Nat)
    (enough : Fits offer (gap home w)) (free : Fits donor offer) :
    Fits (add home offer) w ∧
    add (sub (add home offer) w) (sub donor offer) = sub (add home donor) w := by
  constructor
  · exact (fundable home offer w).mp enough
  · funext b
    specialize enough b
    specialize free b
    simp only [gap, sub, add] at *
    omega

/-- Donor export, arbitrary delay (modelled by other transitions), unique
    import and a fresh check. A stale probe never authorizes a hold. -/
def arrival (s : State B) (v : B → Nat) : State B :=
  {s with flight := sub s.flight v, free := add s.free v}

theorem receiveAndRetry {s : State B} (v here w : B → Nat)
    [Decidable (Fits (add here v) w)] (history : Reachable s)
    (owned : Fits s.free here) (ticket : Fits s.flight v) :
    Reachable (attempt (arrival s v) (add here v) w) := by
  have landed : Reachable (arrival s v) := .next history (.importRights s v ticket)
  unfold attempt
  split
  · rename_i fits
    apply Reachable.next landed
    apply Step.hold
    intro b
    specialize owned b
    specialize fits b
    simp only [arrival, add] at *
    omega
  · exact landed

theorem safeExport {s : State B} (peer offer : B → Nat) (history : Reachable s)
    (owned : Fits s.free peer) (free : Fits peer offer) : Reachable (send s offer) :=
  .next history (.exportRights s offer (fun b => Nat.le_trans (free b) (owned b)))

/- Serial projection. For a stable pair, batch size and direction may vary
   arbitrarily. The caller supplies actual costs bounded by each hold. -/
inductive Serial : (B → Nat) → (B → Nat) → List ((B → Nat) × (B → Nat)) → Nat → Prop
  | done (a b) : Serial a b [] 0
  | accept {a b w c v rest n} (ok : Fits v (gap a w)) (free : Fits b v) (valid : Fits w c)
      (tail : Serial (add (sub (add a v) w) (sub w c)) (sub b v) rest n) :
      Serial a b ((w,c)::rest) (n+1)
  | reject {a b w c rest n} (no : ¬ Fits b (gap a w)) (tail : Serial a b rest n) :
      Serial a b ((w,c)::rest) n
  | swap {a b rest n} (tail : Serial b a rest n) : Serial a b rest n

open Classical in
noncomputable def pooled (x : B → Nat) : List ((B → Nat) × (B → Nat)) → Nat
  | [] => 0
  | (w,c)::tail => if Fits x w then pooled (sub x c) tail + 1 else pooled x tail

theorem serialExact {a b : B → Nat} {jobs n} (run : Serial a b jobs n) :
    pooled (add a b) jobs = n := by
  induction run with
  | done => rfl
  | @accept a b w c v rest n ok free valid _ ih =>
    have enough := (funded a b w v ok free).1
    have fit := (fundable a b w).mp (fun i => Nat.le_trans (ok i) (free i))
    have eq : add (add (sub (add a v) w) (sub w c)) (sub b v) = sub (add a b) c := by
      funext i
      specialize valid i
      specialize enough i
      specialize free i
      simp only [add, sub] at *
      omega
    rw [eq] at ih
    rw [pooled, if_pos fit, ih]
  | @reject a b w c rest n no _ ih =>
    rw [pooled, if_neg (fun h => no ((fundable a b w).mpr h)), ih]
  | @swap a b rest n _ ih =>
    have eq : add a b = add b a := by funext i; exact Nat.add_comm _ _
    rw [eq, ih]

/- A state includes the suffix of the fixed exogenous workload, both
   inventories, open receipts and the delivery schedule. Only feasible
   actions are edges. The benchmark is an entire path of that system. -/
variable {S : Type} {edge : S → Nat → S → Prop}
inductive Path (edge : S → Nat → S → Prop) (V : S → Nat) : S → S → Nat → Nat → Prop
  | stop (s) : Path edge V s s 0 0
  | go {s u t reward total loss} (step : edge s reward u)
      (tail : Path edge V u t total loss) :
      Path edge V s t (reward+total) ((V s - (reward + V u)) + loss)

theorem telescope {V : S → Nat} (upper : ∀ s r t, edge s r t → r + V t ≤ V s)
    {s t a loss} (run : Path edge V s t a loss) :
    a + V t + loss = V s := by
  induction run with
  | stop => omega
  | go step _ ih =>
    have := upper _ _ _ step
    omega

/-- The oracle can reach a different terminal state. Any feasible rival
    is bounded. An attaining rival gives equality, even with transfer delays. -/
theorem cumulative {V : S → Nat} (upper : ∀ s r t, edge s r t → r + V t ≤ V s)
    {s t u a loss opt other} (run : Path edge V s t a loss)
    (rival : Path edge V s u opt other) (ended : V t = 0) :
    opt - a ≤ loss ∧ (opt = V s → opt - a = loss) := by
  have := telescope upper run
  have := telescope upper rival
  omega

/-- No oracle computation needed. Each past accepted job still ties up at
    least w in spent or held capacity, and each new hold costs at least
    w+extra in a fixed nonnegative projection. No releases of scored jobs. -/
inductive Load (budget w extra : Nat) : Nat → Nat → Prop
  | empty : Load budget w extra 0 0
  | hold {n used cost} (past : Load budget w extra n used)
      (fits : used + cost ≤ budget) (large : w + extra ≤ cost) :
      Load budget w extra (n+1) (used+cost)
  | refund {n used next} (past : Load budget w extra n used)
      (floor : n*w ≤ next) (drops : next ≤ used) : Load budget w extra n next
  | wait {n used} (past : Load budget w extra n used) : Load budget w extra n used

theorem charged {budget w extra n used} (h : Load budget w extra n used) :
    n*w ≤ used ∧ n*w ≤ budget - extra := by
  induction h with
  | empty => simp
  | hold _ _ _ ih => rw [Nat.add_mul, Nat.one_mul]; omega
  | refund _ _ _ ih => omega
  | wait _ ih => exact ih

theorem certificate {budget w extra opt used a attempts misses : Nat}
    (positive : 0 < w) (rival : Load budget w extra opt used)
    (offers : opt ≤ attempts) (covered : attempts ≤ a + misses) :
    opt - a ≤ min misses (min attempts ((budget - extra) / w) - a) := by
  have cap := (Nat.le_div_iff_mul_le positive).mpr (charged rival).2
  omega

/-- A sharper cut if k holds, including the new one, coexist at
    the last successful reserve. Every other job consumes at least w. -/
theorem lastCut (n w extra k budget : Nat) (live : k ≤ n)
    (ok : (n-k)*w + k*(w+extra) ≤ budget) : n*w + k*extra ≤ budget := by
  rw [Nat.mul_add, ← Nat.add_assoc, ← Nat.add_mul, Nat.sub_add_cancel live] at ok
  exact ok

/-- Repeated blind epochs. Each gets 4m fresh unit rights. Before any
    further ticket can arrive, demand of 4m hits the less stocked home.
    The clairvoyant leaves one at the other home. -/
def blind (m : Nat) : List (Nat × Nat) → Nat
  | [] => 0
  | (a,b)::xs => min a b + blind m xs

theorem linear (m : Nat) (positive : 0 < m) (xs : List (Nat × Nat))
    (feasible : ∀ x ∈ xs, x.1 + x.2 ≤ 4*m) :
    xs.length * (2*m-1) + blind m xs ≤ xs.length * (4*m-1) := by
  induction xs with
  | nil => simp [blind]
  | cons x xs ih =>
    have h := feasible x (by simp)
    specialize ih (fun y hy => feasible y (by simp [hy]))
    rcases x with ⟨a,b⟩
    simp only [List.length_cons, Nat.add_mul, Nat.one_mul, blind] at *
    omega

/-- The final successful reserve can see at least this many live holds
    under the FIFO rule. At most offers-n jobs were declined anywhere. -/
def liveFloor (depth smallest offers n : Nat) : Nat :=
  min depth (max 1 (smallest - (offers - n)))

theorem fifoCut (n offers smallest depth group accepted live : Nat)
    (size : smallest ≤ group)
    (active : 1 ≤ accepted) (missed : group - accepted ≤ offers - n)
    (fifo : min depth accepted ≤ live) (count : live ≤ n)
    (capacity : (n-live)*56 + live*88 ≤ 22400) :
    n*56 + liveFloor depth smallest offers n * 32 ≤ 22400 := by
  have cut := lastCut n 56 32 live 22400 count capacity
  unfold liveFloor
  omega

/-- Machine-checkable thresholds for the 400-attempt experiment.
    The first disjunct handles a last window with no success. -/
theorem replayCap (n depth width smallest : Nat) (d : depth = 1 ∨ depth = 8)
    (sizes : 5 ≤ width ∧ 1 ≤ smallest)
    (cut : n ≤ 400 - width ∨ n*56 + liveFloor depth smallest 400 n * 32 ≤ 22400) :
    n ≤ 399 ∧ (depth = 8 → 12 ≤ smallest → n ≤ 395) ∧
    (depth = 8 → 4 ≤ smallest → n ≤ 398) := by
  unfold liveFloor at cut
  omega

/-- One immutable transfer ID in isolation. The sender row survives lost
    replies and handoff. Import requires evidence of that row. Other IDs
    interleave through the aggregate Step invariant. -/
structure Mail where
  sent : Bool
  landed : Bool
  debits : Nat
  credits : Nat

inductive Durable : Mail → Prop
  | initial : Durable ⟨false, false, 0, 0⟩
  | exportOnce {m} (past : Durable m) (fresh : m.sent = false) :
      Durable {m with sent := true, debits := m.debits+1}
  | importOnce {m} (past : Durable m) (signed : m.sent = true) (fresh : m.landed = false) :
      Durable {m with landed := true, credits := m.credits+1}
  | retryOrCrash {m} (past : Durable m) : Durable m

theorem receipt {m : Mail} (history : Durable m) :
    m.debits = m.sent.toNat ∧ m.credits = m.landed.toNat ∧ m.credits ≤ m.debits := by
  induction history with
  | initial => decide
  | exportOnce _ fresh ih =>
    simp [fresh] at ih
    simp [ih]
    omega
  | importOnce _ signed fresh ih =>
    simp [signed, fresh] at ih
    simp [ih, signed]
  | retryOrCrash _ ih => exact ih

theorem balancedTight (m rounds : Nat) (positive : 0 < m) :
    rounds * (2*m-1) + blind m (List.replicate rounds (2*m, 2*m)) = rounds * (4*m-1) := by
  induction rounds with
  | zero => simp [blind]
  | succ n ih =>
    rw [List.replicate_succ, blind, Nat.succ_mul n, Nat.succ_mul n]
    omega

#print axioms receipt
#print axioms balancedTight
#print axioms fundable
#print axioms funded
#print axioms receiveAndRetry
#print axioms safeExport
#print axioms serialExact
#print axioms cumulative
#print axioms certificate
#print axioms lastCut
#print axioms linear
#print axioms fifoCut
#print axioms replayCap
end Hybrid
