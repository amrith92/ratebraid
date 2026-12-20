import Lean

namespace RatebraidFormal.Survival

/-- R = free slots + grants so far in this horizon. Expirations raise R.
    No release is borrowed before it occurs. -/
def unlock (R burst elapsed horizon : Nat) :=
  if R ≤ burst then R else
    min R (burst + elapsed / (1 + (horizon-1) / (R-burst)))

theorem bounded (R b t H : Nat) : unlock R b t H ≤ R := by
  unfold unlock
  split <;> omega

/-- While a horizon is active, keep at least one slot for later when
    the inventory is greater than the initial burst. -/
theorem runway {R b t H : Nat} (room : b < R) (during : t < H) :
    unlock R b t H < R := by
  have h := Nat.mod_lt (H-1) (by omega : 0 < R-b)
  have q := Nat.mod_add_div (H-1) (R-b)
  have lt : t / (1+(H-1)/(R-b)) < R-b := by
    apply (Nat.div_lt_iff_lt_mul (Nat.add_pos_left (Nat.zero_lt_succ 0) ((H-1)/(R-b)))).mpr
    rw [Nat.mul_add, Nat.mul_one]
    omega
  unfold unlock
  split <;> omega

theorem allow {limit live paid grant b t H : Nat}
    (used : live ≤ limit)
    (ok : grant ≤ unlock (limit-live+paid) b t H - paid) :
    live + grant ≤ limit := by
  have := bounded (limit-live+paid) b t H
  omega

/-- Same-epoch commits preserve R and confirmed retirement increases it. -/
theorem inventory {limit live paid grant expired : Nat}
    (fits : live + grant ≤ limit) (old : expired ≤ live) :
    limit - (live-expired+grant) + (paid+grant) = limit-live+paid+expired := by omega

theorem isolation {l1 l2 a b margin cap : Nat}
    (plan : l1+l2+margin ≤ cap) (first : a ≤ l1) (second : b ≤ l2) :
    a+b+margin ≤ cap := by omega

/-- An initial cohort with remaining lifetime r is rounded up to
    the first complete boundary. A new grant waits a full extra bin. -/
theorem initialExpiry {r w : Nat} (positive : 0 < r) (width : 0 < w) :
    r ≤ (1+(r-1)/w)*w ∧ (1+(r-1)/w)*w < r+w := by
  have := Nat.mod_lt (r-1) width
  have identity := Nat.mod_add_div (r-1) w
  rw [Nat.add_mul, Nat.one_mul, Nat.mul_comm ((r-1)/w)]
  omega

theorem freshExpiry {now w D : Nat} (width : 0 < w) (span : D ≤ 64*w) :
    now+D ≤ (now/w+65)*w := by
  have := Nat.mod_lt now width
  have identity := Nat.mod_add_div now w
  rw [Nat.add_mul, Nat.mul_comm (now/w)]
  omega

/-- The same credit envelope applies to the issuer and each service lane. -/
inductive Balance (cap : Nat) : Nat → Nat → Nat → Prop where
  | init {b : Nat} (small : b ≤ cap) : Balance cap b 0 0
  | step {b earned paid : Nat} (past : Balance cap b earned paid)
      (e d : Nat) (ok : d ≤ min cap (b+e)) :
      Balance cap (min cap (b+e)-d) (earned+e) (paid+d)

theorem envelope {cap b earned paid : Nat} (h : Balance cap b earned paid) :
    b ≤ cap ∧ b+paid ≤ cap+earned := by
  induction h with
  | init h => omega
  | step _ _ _ _ ih => omega

/-- A slot cannot be replayed. Issuance replaces only an absent or
    expired entry. Rejecting a key never charges the credential. -/
inductive Slot : Nat → Nat → Nat → Prop where
  | empty : Slot 0 0 0
  | issue {issued used lost : Nat} (h : Slot issued used lost)
      (vacant : issued = used + lost) : Slot (issued+1) used lost
  | redeem {issued used lost : Nat} (h : Slot issued used lost)
      (live : used+lost < issued) : Slot issued (used+1) lost
  | expire {issued used lost : Nat} (h : Slot issued used lost)
      (live : used+lost < issued) : Slot issued used (lost+1)

theorem once {issued used lost : Nat} (h : Slot issued used lost) :
    used+lost ≤ issued ∧ issued ≤ used+lost+1 := by
  induction h <;> omega

/-- A strictly separated interval certifies ordering if the two
    population values lie in their stated intervals. -/
theorem confidence {v a lower upper : Nat}
    (verified : lower ≤ v) (anon : a ≤ upper) (separate : upper < lower) :
    a < v := by omega

/-- A shared cap across sets. Legacy spend during a neutral period
    can exceed the new ceiling, but cannot grow again until it fits. -/
theorem shared {used ceiling delta : Nat}
    (fits : delta ≤ ceiling - used) : used + delta ≤ max used ceiling := by omega

theorem held {unlocked used share : Nat} (s : share ≤ 100)
    (fits : used ≤ (unlocked*share)/100) : used*100 ≤ unlocked*share ∧ used ≤ unlocked := by
  have h := (Nat.le_div_iff_mul_le (by decide : 0 < 100)).mp fits
  have := Nat.mul_le_mul_left unlocked s
  omega

/-- The internal survival call uses one shared balance per lane. Every
    selection (including the open lottery) must still fit the original
    min of whole service credits and unlocked inventory. -/
inductive Batch (cap openCap : Nat) : Nat → Nat → Prop where
  | start : Batch cap openCap 0 0
  | verified {n o : Nat} (past : Batch cap openCap n o)
      (credit : n < cap) : Batch cap openCap (n+1) o
  | lottery {n o : Nat} (past : Batch cap openCap n o)
      (credit : n < cap) (sharedLeft : o < openCap) : Batch cap openCap (n+1) (o+1)

theorem batchLimit {cap openCap grants anon : Nat} (h : Batch cap openCap grants anon) :
    grants ≤ cap ∧ anon ≤ openCap ∧ anon ≤ grants := by
  induction h <;> omega

theorem batchSafe {limit live paid b t H service openCap grants anon : Nat}
    (valid : live ≤ limit)
    (run : Batch (min service (unlock (limit-live+paid) b t H - paid)) openCap grants anon) :
    live + grants ≤ limit ∧ grants ≤ service ∧ anon ≤ openCap := by
  have bd := batchLimit run
  exact ⟨allow (paid:=paid) (b:=b) (t:=t) (H:=H) valid (by omega), by omega, by omega⟩

end RatebraidFormal.Survival
#print axioms RatebraidFormal.Survival.bounded
#print axioms RatebraidFormal.Survival.runway
#print axioms RatebraidFormal.Survival.allow
#print axioms RatebraidFormal.Survival.inventory
#print axioms RatebraidFormal.Survival.isolation
#print axioms RatebraidFormal.Survival.initialExpiry
#print axioms RatebraidFormal.Survival.freshExpiry
#print axioms RatebraidFormal.Survival.envelope
#print axioms RatebraidFormal.Survival.once
#print axioms RatebraidFormal.Survival.confidence
#print axioms RatebraidFormal.Survival.shared
#print axioms RatebraidFormal.Survival.held
#print axioms RatebraidFormal.Survival.batchLimit
#print axioms RatebraidFormal.Survival.batchSafe
