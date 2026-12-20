import Lean

namespace RatebraidFormal.Deadline

/-- The shared service lane cannot pay before ceil((period-balance)/rate).
    Extra clipping and intermediate debits only reduce this balance. -/
theorem serviceDelay {period balance rate dt actual : Nat}
    (short : balance < period) (bound : actual ≤ balance + rate * dt)
    (early : dt < 1 + (period - balance - 1) / rate) : actual < period := by
  have h := Nat.mul_le_mul_left rate (show dt ≤ (period - balance - 1) / rate by omega)
  have m := Nat.mod_add_div (period - balance - 1) rate
  omega

/-- Between two bin changes and within one epoch, spacing is constant
    because a debit lowers room by exactly the amount added to spent. -/
theorem stableInventory {room spent k : Nat} (fits : k ≤ room) :
    room - k + (spent+k) = room + spent := by omega

theorem noTick {elapsed pace dt : Nat} (pos : pace > 0)
    (early : dt < pace - elapsed % pace) :
    (elapsed+dt) / pace = elapsed / pace := by
  have m := Nat.mod_add_div elapsed pace
  have a : elapsed / pace ≤ (elapsed+dt) / pace := by
    apply (Nat.le_div_iff_mul_le pos).mpr
    rw [Nat.mul_comm]
    omega
  have b : (elapsed+dt) / pace < elapsed / pace + 1 := by
    apply (Nat.div_lt_iff_lt_mul pos).mpr
    rw [Nat.add_mul, Nat.one_mul, Nat.mul_comm (elapsed / pace)]
    omega
  omega

theorem paceDelay {elapsed pace dt burst spent boundary horizon : Nat}
    (pos : pace > 0) (empty : burst + elapsed / pace ≤ spent)
    (early : dt < min (min boundary (horizon-elapsed)) (pace - elapsed % pace)) :
    dt < boundary ∧ elapsed+dt < horizon ∧ burst + (elapsed+dt) / pace ≤ spent := by
  rw [noTick pos (show dt < pace - elapsed % pace by omega)]
  omega

theorem sustainedDelay {fraction spacing dt : Nat} (early : dt < spacing - fraction) :
    fraction + dt < spacing := by omega

/-- Both service and inventory must permit the chosen lane.
    Time is elapsed since publication. The endpoint is exclusive. -/
theorem noTimelyGrant {so io sn inn boundTime age ttl now t : Nat}
    (certificate : boundTime ≤ min (max so io) (max sn inn))
    (reject : now + (ttl-age) ≤ boundTime)
    (grant : (so ≤ t ∧ io ≤ t) ∨ (sn ≤ t ∧ inn ≤ t)) :
    now + (ttl-age) ≤ t := by omega

/-- Each offer may earn p units. Saturation and ignored offers discard units.
    Only a predictive refusal spends 100. -/
inductive Pressure (p : Nat) : Nat → Nat → Nat → Prop where
  | start : Pressure p 0 0 0
  | keep {n r c x : Nat} (past : Pressure p n r c)
      (earn : x ≤ min 100 (c+p)) : Pressure p (n+1) r x
  | refuse {n r c : Nat} (past : Pressure p n r c)
      (paid : 100 ≤ c+p) : Pressure p (n+1) (r+1) 0

theorem pressureBound {p n r c : Nat} (trace : Pressure p n r c) :
    100*r + c ≤ p*n := by
  induction trace with
  | start => simp
  | keep past earn ih => rw [Nat.mul_succ]; omega
  | refuse past paid ih => rw [Nat.mul_succ, Nat.mul_succ]; omega

theorem resizeNoMint (credit cap period : Nat) :
    min credit (cap*period) ≤ credit := Nat.min_le_left _ _

theorem replacementSafe {row limit held due now grace : Nat}
    (available : row < limit - held) (expired : due ≤ now) (old : grace ≤ now-due) :
    row + held < limit ∧ due + grace ≤ now := by omega

/-- Per-lane inventory. Drop, purge and reclassification are stuttering
    steps. Even a late grant incurs both charges. -/
inductive Lane (capacity : Nat) : Nat → Nat → Nat → Nat → Prop where
  | start (opening : Nat) (fit : opening ≤ capacity) : Lane capacity opening opening 0 0
  | release {a live keys service : Nat} (past : Lane capacity a live keys service)
      (k : Nat) (paid : k ≤ live) : Lane capacity a (live-k) keys service
  | commit {a live keys service : Nat} (past : Lane capacity a live keys service)
      (room : live < capacity) : Lane capacity a (live+1) (keys+1) (service+1)
  | discard {a live keys service : Nat} (past : Lane capacity a live keys service) :
      Lane capacity a live keys service

theorem conservation {cap opening live keys service : Nat} (history : Lane cap opening live keys service) :
    live ≤ cap ∧ live ≤ opening + keys ∧ keys = service := by
  induction history <;> omega

/-- A foreign key can use an occupied row only after its grace.
    This trace ends before the incumbent renewal. It excludes clock
    translations and other writers that do not use the restrictive gate. -/
inductive Contenders (due grace : Nat) : Bool → Prop where
  | start : Contenders due grace true
  | skip {present : Bool} (past : Contenders due grace present) : Contenders due grace present
  | replace {present : Bool} (past : Contenders due grace present)
      (now : Nat) (before : now ≤ due) (allowed : due+grace ≤ now) :
      Contenders due grace false

theorem tiePreserved {due grace : Nat} {present : Bool} (positive : grace > 0)
    (run : Contenders due grace present) : present = true := by
  induction run with
  | start => rfl
  | skip past ih => exact ih
  | replace past now before allowed ih => omega

/-- Worst-case completion of missing labels, before any statistical
    extrapolation. A positive separation survives all such completions. -/
theorem auditCompletion {knownOpen verified missing openActual verifiedActual openN verifiedN : Nat}
    (lo : knownOpen ≤ openActual) (hi : verifiedActual ≤ verified+missing)
    (gap : (verified+missing)*openN < knownOpen*verifiedN) :
    verifiedActual*openN < openActual*verifiedN := by
  exact Nat.lt_of_le_of_lt (Nat.mul_le_mul_right _ hi)
    (Nat.lt_of_lt_of_le gap (Nat.mul_le_mul_right _ lo))

end RatebraidFormal.Deadline
#print axioms RatebraidFormal.Deadline.serviceDelay
#print axioms RatebraidFormal.Deadline.stableInventory
#print axioms RatebraidFormal.Deadline.noTick
#print axioms RatebraidFormal.Deadline.paceDelay
#print axioms RatebraidFormal.Deadline.sustainedDelay
#print axioms RatebraidFormal.Deadline.noTimelyGrant
#print axioms RatebraidFormal.Deadline.pressureBound
#print axioms RatebraidFormal.Deadline.resizeNoMint
#print axioms RatebraidFormal.Deadline.replacementSafe
#print axioms RatebraidFormal.Deadline.conservation
#print axioms RatebraidFormal.Deadline.tiePreserved
#print axioms RatebraidFormal.Deadline.auditCompletion
