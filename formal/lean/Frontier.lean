import Lean

/-!
Two local credit accounts. Only authenticated requests may spend protected
credits. A ready set has verified demand v and open demand a measured in
successful key checks available at a common timestamp. p and s are whole
permits available now. f is a configurable *per ready set* open floor.
No assumption about future arrivals enters the optimization.
-/
namespace RatebraidFormal.Frontier

def floorOpen (a s f : Nat) := min a (min s f)
def verified (v a p s f : Nat) := min v (p + s - floorOpen a s f)
def opened (v a p s f : Nat) := min a (s - (verified v a p s f - p))

def Feasible (v a p s f x y : Nat) : Prop :=
  x ≤ v ∧ y ≤ a ∧ y ≤ s ∧ x + y ≤ p + s ∧ floorOpen a s f ≤ y

theorem feasible (v a p s f : Nat) :
    Feasible v a p s f (verified v a p s f) (opened v a p s f) := by
  unfold Feasible opened verified floorOpen
  omega

theorem optimal {v a p s f x y : Nat} (h : Feasible v a p s f x y) :
    x ≤ verified v a p s f ∧
    x + y ≤ verified v a p s f + opened v a p s f := by
  unfold Feasible at h
  unfold opened verified
  unfold floorOpen at *
  omega

/-- No loss of service to verified traffic within its available reserve. -/
theorem isolation (v a p s f : Nat) :
    min v p ≤ verified v a p s f := by
  unfold verified floorOpen
  omega

/-- An implementation can stop the verified scan at p+s-min(s,f), then
    serve the open queue, then resume the verified scan with any leftovers. -/
def first (v p s f : Nat) := min v (p + s - min s f)
def second (v a p s f : Nat) := min a (s - (first v p s f - p))
def third (v a p s f : Nat) :=
  min (v - first v p s f) (p + s - first v p s f - second v a p s f)

theorem phases (v a p s f : Nat) :
    first v p s f + third v a p s f = verified v a p s f ∧
    second v a p s f = opened v a p s f := by
  unfold third second first opened verified floorOpen
  omega

/-- Finite exchangeable schedules. Every open candidate appears in the
    same number of winning positions. The last inequality maximizes
    verified grants plus expected legitimate open grants, scaled by n. -/
theorem objective {v a p s f x y n good : Nat} (h : Feasible v a p s f x y)
    (bound : good ≤ n) :
    x*n + y*good ≤ verified v a p s f*n + opened v a p s f*good := by
  obtain ⟨hx,ht⟩ := optimal h
  have h1 := Nat.mul_le_mul_right (n-good) hx
  have h2 := Nat.mul_le_mul_right good ht
  simp only [Nat.mul_sub, Nat.add_mul] at h1 h2
  have h3 := Nat.mul_le_mul_left x bound
  have h4 := Nat.mul_le_mul_left (verified v a p s f) bound
  omega

theorem fairCount {worlds n wins k : Nat}
    (uniform : n*wins = worlds*k) (good : Nat) :
    n * (good*wins) = worlds * (good*k) := by
  rw [Nat.mul_left_comm, uniform, Nat.mul_left_comm good]

/-- In adversarial order all malicious candidates can precede legitimate
    ones. With no distinguishing signal any deterministic choice of k can
    itself be labeled in this order. -/
theorem hostileOrder (good bad k : Nat) (cap : k ≤ good + bad) :
    k - min bad k = k - bad ∧ k - bad ≤ good := by omega

/-- Credit accounting is in permit-period units. Refill is clipped at the
    account capacity. Rejections are represented by zero spend. -/
def refill (cap bal incoming : Nat) := min cap (bal + incoming)

theorem account {cap bal incoming debit : Nat}
    (ok : debit ≤ refill cap bal incoming) :
    refill cap bal incoming - debit ≤ cap ∧
    refill cap bal incoming - debit + debit ≤ bal + incoming := by
  unfold refill at *
  omega

theorem splitSpend {p s x y : Nat} (capacity : x + y ≤ p + s) (openBound : y ≤ s) :
    min p x ≤ p ∧ (x - p) + y ≤ s ∧ min p x + ((x - p) + y) = x + y := by omega

theorem scaleSpend {bal units period : Nat} (pos : 0 < period)
    (ok : units ≤ bal / period) : units * period ≤ bal :=
  (Nat.le_div_iff_mul_le pos).mp ok

/-- Telescoping interval bound, independent of frame sizes or ordering. -/
inductive History (cap : Nat) : Nat → Nat → Nat → Nat → Prop where
  | start (b : Nat) (small : b ≤ cap) : History cap b b 0 0
  | step {start b earned paid : Nat} (h : History cap start b earned paid)
      (e d : Nat) (ok : d ≤ refill cap b e) :
      History cap start (refill cap b e - d) (earned+e) (paid+d)

theorem envelope {cap initial b earned paid : Nat}
    (h : History cap initial b earned paid) :
    b ≤ cap ∧ b + paid ≤ initial + earned ∧ initial ≤ cap := by
  induction h with
  | start small => omega
  | step h e d ok ih =>
    obtain ⟨small,law⟩ := account ok
    omega

theorem aggregate {cp cs bp bs ip is ep es dp ds : Nat}
    (hp : History cp ip bp ep dp) (hs : History cs is bs es ds) :
    dp + ds ≤ cp + cs + ep + es ∧ ds ≤ cs + es := by
  have hp1 := envelope hp
  have hs1 := envelope hs
  omega

theorem clockClamp (cap elapsed : Nat) (period : Nat) (bal : Nat) :
    refill (cap*period) bal (cap * min period elapsed) =
    refill (cap*period) bal (cap * elapsed) := by
  by_cases small : period ≤ elapsed
  · rw [Nat.min_eq_left small]
    have := Nat.mul_le_mul_left cap small
    unfold refill
    omega
  · rw [Nat.min_eq_right (by omega)]

/-- Epochs have width w, and the active bin plus m preceding bins are
    retained. Any still-live debit must be in this range. -/
theorem covers {w m horizon now t : Nat} (pos : 0 < w)
    (span : horizon ≤ m*w) (live : now < t+horizon) :
    now / w ≤ t / w + m := by
  have rem := Nat.mod_lt t pos
  have eq := Nat.mod_add_div t w
  apply Nat.le_of_lt_succ
  apply (Nat.div_lt_iff_lt_mul pos).mpr
  rw [Nat.succ_mul, Nat.add_mul, Nat.mul_comm (t/w) w]
  omega

/-- By horizon + w when w divides horizon, each former debit has
    necessarily fallen out. Works also for rounded m*w. -/
theorem releases {w m now t : Nat} (pos : 0 < w)
    (old : t + m*w + w ≤ now) :
    t / w + m < now / w := by
  change Nat.succ (t / w + m) ≤ now / w
  apply (Nat.le_div_iff_mul_le pos).mpr
  rw [Nat.succ_mul, Nat.add_mul]
  have := Nat.div_mul_le_self t w
  omega

theorem roll {used dropped added limit live : Nat}
    (fits : used ≤ limit) (retired : dropped ≤ used)
    (room : added ≤ limit - (used - dropped))
    (covered : live ≤ used - dropped + added) :
    live ≤ limit ∧ used - dropped + added ≤ limit := by omega

/-- At most B account debits in a key lifetime if total starting
    capacity and the refill earned in that lifetime fit B*T. -/
theorem occupancy {cp cs bp bs ip is ep es dp ds budget period live : Nat}
    (hp : History cp ip bp ep dp) (hs : History cs is bs es ds)
    (pos : 0 < period) (covered : live * period ≤ dp + ds)
    (sized : cp + cs + ep + es ≤ budget * period) :
    live ≤ budget := by
  have h := aggregate hp hs
  exact Nat.le_of_mul_le_mul_right (by omega : live * period ≤ budget * period) pos

theorem floorClip (a left s f : Nat) :
    floorOpen (min a left) s f = floorOpen a s (min f left) := by
  unfold floorOpen
  omega

end RatebraidFormal.Frontier
#print axioms RatebraidFormal.Frontier.feasible
#print axioms RatebraidFormal.Frontier.optimal
#print axioms RatebraidFormal.Frontier.isolation
#print axioms RatebraidFormal.Frontier.phases
#print axioms RatebraidFormal.Frontier.objective
#print axioms RatebraidFormal.Frontier.fairCount
#print axioms RatebraidFormal.Frontier.hostileOrder
#print axioms RatebraidFormal.Frontier.account
#print axioms RatebraidFormal.Frontier.splitSpend
#print axioms RatebraidFormal.Frontier.scaleSpend
#print axioms RatebraidFormal.Frontier.envelope
#print axioms RatebraidFormal.Frontier.aggregate
#print axioms RatebraidFormal.Frontier.clockClamp
#print axioms RatebraidFormal.Frontier.covers
#print axioms RatebraidFormal.Frontier.releases
#print axioms RatebraidFormal.Frontier.roll
#print axioms RatebraidFormal.Frontier.occupancy
#print axioms RatebraidFormal.Frontier.floorClip
