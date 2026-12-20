import Lean

namespace RatebraidFormal.Ceiling

/-- A and B are per-grant expected values scaled to a common denominator.
    Moving d grants to the higher quality class weakly improves the objective. -/
theorem exchange (x y d A B : Nat) (h : B ≤ A) :
    x*A + (y+d)*B ≤ (x+d)*A + y*B := by
  have := Nat.mul_le_mul_left d h
  simp only [Nat.add_mul]
  omega

theorem endpoints (x y u v A B : Nat) (same : x+y=u+v)
    (more : x ≤ u) (quality : B ≤ A) : x*A+y*B ≤ u*A+v*B := by
  have h := exchange x v (u-x) A B quality
  rw [show x+(u-x)=u by omega, show v+(u-x)=y by omega] at h
  exact h

/-- Legitimate V and O, compromised C in verified and R in open. -/
theorem crossover (V O C R : Nat) :
    O*(V+C) ≤ V*(O+R) ↔ O*C ≤ V*R := by
  rw [Nat.mul_add, Nat.mul_add, Nat.mul_comm O V]
  omega

theorem traceThreshold (m : Nat) (valid : m ≤ 400) :
    15*(85+m) ≤ 85*(415-m) ↔ m ≤ 340 := by omega

/-- Equal inclusion across a finite family of hidden-label assignments. -/
theorem expectation {n g k worlds wins : Nat} (uniform : n*wins = worlds*k) :
    n*(g*wins) = worlds*(g*k) := by
  rw [Nat.mul_left_comm, uniform, Nat.mul_left_comm g]

/-- With fewer than L units of reserve consumption in a D-long
    half-open interval, no extra debit fits past the ceiling. -/
theorem pacing {D L b d n elapsed : Nat} (_step : 0 < d) (burst : b ≤ L)
    (rate : D ≤ (L-b+1)*d) (short : elapsed < D)
    (envelope : n*d ≤ b*d + elapsed) : n ≤ L := by
  by_cases bad : n ≤ L
  · exact bad
  have h := Nat.mul_le_mul_right d (show b+(L-b+1) ≤ n by omega)
  rw [Nat.add_mul] at h
  omega

/-- For any partition into k adjacent lifetime windows, no more than
    L grants per window implies this long-run upper bound. -/
theorem windows (L : Nat) (sizes : List Nat) (fits : ∀ n ∈ sizes, n ≤ L) :
    sizes.sum ≤ sizes.length * L := by
  induction sizes with
  | nil => simp
  | cons a xs ih =>
    have ha := fits a (by simp)
    have rest := ih (by intro n hn; exact fits n (by simp [hn]))
    simp only [List.sum_cons, List.length_cons, Nat.succ_mul]
    omega

theorem headroom {total live guard v o : Nat}
    (fits : live + guard + v + o ≤ total) : o ≤ total - live - guard - v := by omega

/-- A deadline budget or queue capacity may further bind each owner.
    One hot owner is sufficient to make the aggregate target impossible. -/
theorem hotOwner {load sent share capacity : Nat} (required : load*share ≤ sent)
    (localBound : sent ≤ capacity) : load*share ≤ capacity := Nat.le_trans required localBound

/-- If a full anonymous grant earns at most g/n in expectation, the
    scaled expected gain cannot exceed the scaled service budget. -/
theorem anonymous {n g k cap reward : Nat} (mean : n*reward ≤ k*g) (fits : k ≤ cap) :
    n*reward ≤ cap*g := Nat.le_trans mean (Nat.mul_le_mul_right g fits)

/-- Class-blind service has mean 20. Current policy takes x verified
    requests first, then samples 100-x open requests uniformly. -/
def priority (m : Nat) := min (85+m) 90

theorem fifoCrossover (m : Nat) (valid : m ≤ 400) :
    (priority m - m)*(415-m)+(100-priority m)*15 ≥ 20*(415-m) ↔ m ≤ 70 := by
  unfold priority
  by_cases small : m ≤ 70
  · have h : 20 ≤ min (85+m) 90 - m := by omega
    have := Nat.mul_le_mul_right (415-m) h
    omega
  · by_cases mid : m ≤ 90
    · have h : min (85+m) 90 - m ≤ 19 := by omega
      have := Nat.mul_le_mul_right (415-m) h
      omega
    · rw [show min (85+m) 90 - m = 0 by omega, Nat.zero_mul]
      omega

/-- Starting at any instant, credit is clipped at cap before each debit.
    The record counts elapsed time and total credit charged. -/
inductive Interval (cap : Nat) : Nat → Nat → Nat → Prop where
  | start {balance : Nat} (small : balance ≤ cap) : Interval cap balance 0 0
  | step {balance elapsed paid : Nat} (past : Interval cap balance elapsed paid)
      (dt cost : Nat) (fits : cost ≤ min cap (balance+dt)) :
      Interval cap (min cap (balance+dt) - cost) (elapsed+dt) (paid+cost)

theorem intervalEnvelope {cap balance elapsed paid : Nat}
    (history : Interval cap balance elapsed paid) :
    balance ≤ cap ∧ balance + paid ≤ cap + elapsed := by
  induction history with
  | start h => omega
  | step _ _ _ _ ih => omega

theorem pacedWindow {D L b d n elapsed balance : Nat} (step : 0 < d) (burst : b ≤ L)
    (rate : D ≤ (L-b+1)*d) (short : elapsed < D)
    (history : Interval (b*d) balance elapsed (n*d)) : n ≤ L := by
  have := intervalEnvelope history
  exact pacing step burst rate short (by omega)

end RatebraidFormal.Ceiling
#print axioms RatebraidFormal.Ceiling.exchange
#print axioms RatebraidFormal.Ceiling.endpoints
#print axioms RatebraidFormal.Ceiling.crossover
#print axioms RatebraidFormal.Ceiling.traceThreshold
#print axioms RatebraidFormal.Ceiling.expectation
#print axioms RatebraidFormal.Ceiling.pacing
#print axioms RatebraidFormal.Ceiling.windows
#print axioms RatebraidFormal.Ceiling.headroom
#print axioms RatebraidFormal.Ceiling.hotOwner
#print axioms RatebraidFormal.Ceiling.anonymous
#print axioms RatebraidFormal.Ceiling.fifoCrossover
#print axioms RatebraidFormal.Ceiling.intervalEnvelope
#print axioms RatebraidFormal.Ceiling.pacedWindow
