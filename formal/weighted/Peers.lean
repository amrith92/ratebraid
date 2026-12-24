import Suppression

namespace Peers
open Weighted
variable {B : Type}
abbrev Vec (B : Type) := B → Nat

def total : List (Vec B) → Vec B
  | [] => fun _ => 0
  | v :: vs => add v (total vs)

/- A probe returns a vector between componentwise min(gap, free) and
   free, inclusive. A zero vector represents a definite refusal. Extras
   may include batch surplus. Once the gap is zero collection stops. -/
inductive Collect : Vec B → List (Vec B) → List (Vec B) → Prop
  | enough (ds) : Collect (fun _ => 0) ds []
  | endGroup (gap) : Collect gap [] []
  | probe {gap free sent ds replies}
      (bounded : Fits free sent) (useful : ∀ b, min (gap b) (free b) ≤ sent b)
      (tail : Collect (sub gap sent) ds replies) :
      Collect gap (free :: ds) (sent :: replies)

theorem callLimit {gap : Vec B} {ds replies limit}
    (run : Collect gap ds replies) (width : ds.length ≤ limit) : replies.length ≤ limit := by
  have h : replies.length ≤ ds.length := by
    clear width
    induction run with
    | enough | endGroup => simp
    | probe _ _ _ ih => simpa using ih
  exact Nat.le_trans h width

/-- Independent of donor order and surplus. No competing changes to the
    observed free stocks. This also applies to a concatenated sweep when
    rights from earlier failed attempts remain at home. -/
theorem residual {gap : Vec B} {ds replies} (run : Collect gap ds replies) :
    sub gap (total replies) = sub gap (total ds) ∧ Fits (total ds) (total replies) := by
  induction run with
  | enough =>
    constructor
    · funext b; simp [sub, total]
    · simp [Fits, total]
  | endGroup => exact ⟨rfl, fun _ => Nat.le_refl _⟩
  | probe bounded useful _ ih =>
    constructor
    · funext b
      have eq := congrFun ih.1 b
      specialize bounded b
      specialize useful b
      simp only [total, sub, add] at *
      omega
    · intro b
      have h := ih.2 b
      specialize bounded b
      simp only [total, add]
      omega

theorem pooledFit {gap : Vec B} {ds replies} (run : Collect gap ds replies) :
    Fits (total replies) gap ↔ Fits (total ds) gap := by
  constructor <;> intro h b <;> specialize h b <;>
    have eq := congrFun (residual run).1 b <;> simp only [sub] at eq <;> omega

/-- Independent tickets are keyed by sender as well as request. Delayed,
    replayed and missing replies have the same per-ID accounting rule. -/
theorem perSender {I : Type} (mail : I → Hybrid.Mail) (valid : ∀ i, Hybrid.Durable (mail i)) :
    ∀ i, (mail i).credits ≤ (mail i).debits ∧ (mail i).debits ≤ 1 := by
  intro i
  obtain ⟨debits, _, h⟩ := Hybrid.receipt (valid i)
  refine ⟨h, ?_⟩
  rw [debits]
  cases (mail i).sent <;> decide

/-- Each unique debit moves free to in-flight. Unrelated legal operations
    and arbitrary delays may interleave. The receiver atomically imports
    only unseen tickets and rechecks its CURRENT balance. Already imported
    rights are part of here, never part of fresh. -/
inductive Execution : State B → Prop
  | initial {s} (ok : Reachable s) : Execution s
  | other {s t} (past : Execution s) (legal : Step s t) : Execution t
  | debit {s} (past : Execution s) (peer offer : Vec B)
      (owned : Fits s.free peer) (ok : Fits peer offer) : Execution (send s offer)
  | finish {s} (past : Execution s) (fresh : List (Vec B)) (here w : Vec B)
      [Decidable (Fits (add here (total fresh)) w)]
      (owned : Fits s.free here) (unique : Fits s.flight (total fresh)) :
      Execution (attempt (Hybrid.arrival s (total fresh)) (add here (total fresh)) w)
  | skip {s} (past : Execution s) : Execution s

theorem conservation {s : State B} (run : Execution s) : Safe s := by
  apply Weighted.conservation
  induction run with
  | initial ok => exact ok
  | other _ legal ih => exact .next ih legal
  | debit _ peer offer owned ok ih => exact Hybrid.safeExport peer offer ih owned ok
  | finish _ fresh here w owned unique ih =>
    exact Hybrid.receiveAndRetry (total fresh) here w ih owned unique
  | skip _ ih => exact ih

theorem noPartialHold (s : State B) (fresh : List (Vec B)) (here w : Vec B)
    [Decidable (Fits (add here (total fresh)) w)]
    (short : ∃ b, add here (total fresh) b < w b) :
    (attempt (Hybrid.arrival s (total fresh)) (add here (total fresh)) w).held = s.held := by
  rw [declineAtomic _ _ _ short]
  rfl

/- Time is measured at fresh miss selection. Cursor advances even for a
   suppressed group. A pending pull never consumes a fresh cursor slot. -/
def slot (groups cursor i : Nat) := (cursor + i) % groups

theorem cycle (groups cursor target : Nat) (c : cursor < groups) (t : target < groups) :
    ∃ offset < groups, ∀ round, slot groups cursor (offset + round * groups) = target := by
  let offset := if cursor ≤ target then target - cursor else groups - cursor + target
  refine ⟨offset, by unfold offset; split <;> omega, ?_⟩
  intro round
  unfold slot
  rw [← Nat.add_assoc, Nat.add_mul_mod_self_right]
  unfold offset
  split
  · rw [show cursor + (target - cursor) = target by omega, Nat.mod_eq_of_lt t]
  · rw [show cursor + (groups - cursor + target) = target + groups by omega,
        Nat.add_mod_right, Nat.mod_eq_of_lt t]

/-- A refusal outstanding at recovery can suppress at most S visits to
    its group. A refusal after recovery for a still-affordable residual
    is impossible on that group. Assumes serial service, stable supply
    and no interruption by unrelated workloads. Indices are zero-based. -/
theorem nextVisit {age skips start recovered g times groups cursor target}
    (old : start ≤ recovered) (history : Suppression.Prefix age skips (Suppression.launch g start) times)
    (c : cursor < groups) (t : target < groups) :
    ∃ i < (skips + 1) * groups, slot groups cursor i = target ∧
      ∀ atTime ∈ times, atTime < recovered + age := by
  obtain ⟨offset, small, correct⟩ := cycle groups cursor target c t
  obtain ⟨h, expired⟩ := Suppression.boundedAfterRecovery old history
  have bound := Nat.mul_le_mul_right groups h
  exact ⟨offset + times.length * groups, by rw [Nat.succ_mul]; omega, correct _, expired⟩

/-- A target last in the cycle and S matching skips attain the bound. -/
theorem tight (groups skips : Nat) (pos : groups > 0) :
    groups - 1 + skips * groups + 1 = (skips+1)*groups ∧
    slot groups 0 (groups-1 + skips*groups) = groups-1 := by
  constructor
  · rw [Nat.succ_mul]; omega
  · unfold slot
    rw [Nat.zero_add, Nat.add_mul_mod_self_right, Nat.mod_eq_of_lt (by omega)]

/-- From the first fresh selection after expiry one rotation suffices.
    I bounds the interval between fresh selections, L the service time
    per peer, and C the final local work. -/
theorem timed {groups cursor target recovered age interval latency limit localCost first finish}
    (c : cursor < groups) (t : target < groups)
    (window : recovered + age ≤ first ∧ first ≤ recovered + age + interval)
    (service : ∀ j < groups, slot groups cursor j = target →
      finish ≤ first + j * interval + limit * latency + localCost) :
    finish ≤ recovered + age + groups * interval + limit * latency + localCost := by
  obtain ⟨j, small, hj⟩ := cycle groups cursor target c t
  have matchSlot := hj 0
  simp only [Nat.zero_mul, Nat.add_zero] at matchSlot
  have h := service j small matchSlot
  have a := Nat.mul_le_mul_right interval (Nat.succ_le_of_lt small)
  rw [Nat.succ_mul] at a
  omega

/-- Apply the collection invariant across disjoint groups. On a stable
    sequence of equal jobs an incomplete decision leaves the credits free.
    Additional successful imports may reduce the next gap even further. -/
inductive Sweep : Vec B → List (List (Vec B)) → Vec B → Prop
  | done (gap) : Sweep gap [] gap
  | group {gap ds rs rest next remaining}
      (probed : Collect gap ds rs) (retained : Fits (sub gap (total rs)) next)
      (tail : Sweep next rest remaining) : Sweep gap (ds :: rest) remaining

theorem sweepBound {gap remaining : Vec B} {groups} (run : Sweep gap groups remaining) :
    Fits (sub gap (total (groups.map total))) remaining := by
  induction run with
  | done => intro b; simp [sub, total]
  | group probed retained _ ih =>
    intro b
    rw [residual probed |>.1] at retained
    specialize retained b
    specialize ih b
    simp only [List.map_cons, total, sub] at *
    simp only [add]
    omega

theorem sweepCompletes {gap remaining : Vec B} {groups} (run : Sweep gap groups remaining)
    (affordable : Fits (total (groups.map total)) gap) : remaining = fun _ => 0 := by
  funext b
  have h := sweepBound run b
  specialize affordable b
  simp only [sub] at h
  omega

/-- Under serial stable service, any group still holding useful rights
    must have skipped every visit so far. It cannot remain unprobed for
    an entire (S+1)-round horizon. Count visits starting at a recovery cut.
    Each visit has a unique offset in a round. -/
theorem cannotMissGroup {age skips start recovered g times groups cursor target}
    (old : start ≤ recovered) (history : Suppression.Prefix age skips (Suppression.launch g start) times)
    (c : cursor < groups) (t : target < groups)
    (unprobed : ∀ offset < groups, (∀ r, slot groups cursor (offset + r*groups) = target) →
      ∀ r, offset + r*groups < (skips+1)*groups → r < times.length) : False := by
  obtain ⟨offset, small, routes⟩ := cycle groups cursor target c t
  have limit := (Suppression.boundedAfterRecovery old history).1
  have h := unprobed offset small routes skips (by rw [Nat.succ_mul]; omega)
  omega

#print axioms sweepBound
#print axioms sweepCompletes
#print axioms cannotMissGroup
#print axioms callLimit
#print axioms residual
#print axioms pooledFit
#print axioms perSender
#print axioms conservation
#print axioms noPartialHold
#print axioms cycle
#print axioms nextVisit
#print axioms tight
#print axioms timed
end Peers
