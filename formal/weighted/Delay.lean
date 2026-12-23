import Std

/- One budget, positive integer maximum W = r+1, irrevocable declines.
   Every admitted request settles before the next local decision. Its
   counterfactual actual cost is defined even when it is declined. -/
namespace Delay

structure Job (r : Nat) where
  hold : Nat
  used : Nat
  positive : 0 < hold
  fits : used ≤ hold
  bounded : hold ≤ r + 1

variable {r : Nat}

def demand (xs : List (Job r)) := (xs.map Job.used).sum

def spend (b : Nat) : List (Job r) → Nat
  | [] => 0
  | j :: js => if j.hold ≤ b then j.used + spend (b - j.used) js else spend b js

theorem floor (b : Nat) (xs : List (Job r)) :
    min (b - r) (demand xs) ≤ spend b xs ∧ spend b xs ≤ b := by
  induction xs generalizing b with
  | nil => simp [spend, demand]
  | cons j js ih =>
    have h := j.fits
    have g := j.bounded
    have hd : demand (j :: js) = j.used + demand js := by simp [demand]
    rw [hd, spend]
    split
    · specialize ih (b - j.used)
      omega
    · specialize ih b
      omega

def witness (r n : Nat) : List (Job r) :=
  List.replicate n ⟨r + 1, 1, by omega, by omega, by omega⟩

theorem hit (r n b : Nat) :
    demand (witness r n) = n ∧ spend b (witness r n) = min (b-r) n := by
  induction n generalizing b with
  | zero => simp [witness, demand, spend]
  | succ n ih =>
    rw [show witness r (n+1) = _ :: witness r n from List.replicate_succ]
    constructor
    · have h := (ih b).1
      simp [demand] at h ⊢
      omega
    · rw [spend]
      split
      · have := (ih (b-1)).2
        simp_all only
        omega
      · have := (ih b).2
        simp_all only
        omega

def served (a b s : Nat) (xs zs ys : List (Job r)) :=
  spend (a-s) xs + spend b zs + spend (b - spend b zs + s) ys

def guarantee (r a b s x z y : Nat) :=
  min (a-s-r) x + min (b+s-r) (min (b-r) z + y)

theorem delayed (a b s : Nat) (xs zs ys : List (Job r)) :
    guarantee r a b s (demand xs) (demand zs) (demand ys) ≤ served a b s xs zs ys := by
  have h := floor (a-s) xs
  have g := floor b zs
  have f := floor (b - spend b zs + s) ys
  unfold served guarantee
  omega

theorem tight (r a b s x z y : Nat) :
    served a b s (witness r x) (witness r z) (witness r y) = guarantee r a b s x z y := by
  unfold served guarantee
  rw [(hit ..).2, (hit ..).2, (hit ..).2]
  omega


/- Envelopes in actual cost units. x = sender total, y = receiver total,
   z = receiver prefix before credit. P is the ideal pooled stock.
   A, B and C are effective sender, early and final receiver stocks.
   Use signed arithmetic so that a surplus is represented exactly. -/
def gap (P A B C x y z : Int) :=
  min P (x+y) - (min A x + min C (min B z + (y-z)))

def loss (P A B C U V E : Int) :=
  max 0 (max (min P U - A) (max (min P E - B) (max (min P V - C)
    (max (min P (U+E) - A - B) (min P (U+V) - A - C)))))

private theorem clip (p x y d : Int) (h : 0 ≤ d) (g : x ≤ y+d) :
    min p x ≤ min p y + d := by omega

theorem envelope (P A B C U V E x y z : Int)
    (hx : 0 ≤ x) (hz : 0 ≤ z) (ht : z ≤ y) (hu : x ≤ U) (hv : y ≤ V) (he : z ≤ E) :
    gap P A B C x y z ≤ loss P A B C U V E := by
  let m := loss P A B C U V E
  have h : loss P A B C U V E ≤ m := Int.le_refl _
  simp only [loss, Int.max_le] at h
  obtain ⟨h0,h1,h2,h3,h4,h5⟩ := h
  let t := min P (x+y)
  have p1 : t ≤ A+m+y := by
    have := clip P (x+y) U y (by omega) (by omega)
    omega
  have p2 : t ≤ B+m+x+(y-z) := by
    have := clip P (x+y) E (x+(y-z)) (by omega) (by omega)
    omega
  have p3 : t ≤ C+m+x := by
    have := clip P (x+y) V x hx (by omega)
    omega
  have p4 : t ≤ A+B+m+(y-z) := by
    have := clip P (x+y) (U+E) (y-z) (by omega) (by omega)
    omega
  have p5 : t ≤ A+C+m := by
    have := clip P (x+y) (U+V) 0 (by omega) (by omega)
    omega
  change t - (min A x + min C (min B z + (y-z))) ≤ m
  clear h1 h2 h3 h4 h5
  omega

theorem sharp (P A B C U V E m : Int)
    (hp : 0 ≤ P) (hu : 0 ≤ U) (he : 0 ≤ E) (hv : E ≤ V)
    (all : ∀ x y z, 0 ≤ x → 0 ≤ z → z ≤ y → x ≤ U → y ≤ V → z ≤ E →
      gap P A B C x y z ≤ m) :
    loss P A B C U V E ≤ m := by
  simp only [loss, Int.max_le]
  refine ⟨?_,?_,?_,?_,?_,?_⟩
  · have h := all 0 0 0 (by omega) (by omega) (by omega) hu (by omega) he
    unfold gap at h
    omega
  · have h := all U 0 0 hu (by omega) (by omega) (by omega) (by omega) he
    unfold gap at h
    omega
  · have h := all 0 E E (by omega) he (by omega) hu hv (by omega)
    unfold gap at h
    omega
  · have h := all 0 V 0 (by omega) (by omega) (by omega) hu (by omega) he
    unfold gap at h
    omega
  · have h := all U E E hu he (by omega) (by omega) hv (by omega)
    unfold gap at h
    omega
  · have h := all U V 0 hu (by omega) (by omega) (by omega) (by omega) he
    unfold gap at h
    omega


/- This is the scalar objective in DelayBound.choose. D = b-r may
   be negative. Sender stock L = a-r must cover the shipment. -/
def cost (h k v q d s : Int) :=
  max (max (h+s) k) (max (v - max 0 (d+s)) (q+s - max 0 (d+s)))

theorem regroup (P L D U V E s : Int) :
    loss P (L-s) (max 0 D) (max 0 (D+s)) U V E =
    cost (max (min P U - L) (min P (U+E) - L - max 0 D))
      (max 0 (min P E - max 0 D)) (min P V) (min P (U+V) - L) D s := by
  unfold loss
  generalize min P U = u
  generalize min P E = e
  generalize min P V = v
  generalize min P (U+E) = f
  generalize min P (U+V) = g
  unfold cost
  apply Int.le_antisymm
  · simp only [Int.max_le]
    omega
  · simp only [Int.max_le]
    omega

def best (h k v q d cap : Int) :=
  max (max (max (max k (q-d)) h) (v-d-cap)) ((h+v-d+1)/2)

def choose (h k v q d cap : Int) :=
  let m := best h k v q d cap
  if m < cost h k v q d 0 then v-d-m else 0

private theorem improves (h k v q d cap s : Int) (hs : 0 ≤ s) (hc : s ≤ cap)
    (hi : cost h k v q d s < cost h k v q d 0) :
    best h k v q d cap ≤ cost h k v q d s ∧ v-d-cost h k v q d s ≤ s := by
  have hd : 0 ≤ d+s := by unfold cost at hi; omega
  generalize eq : cost h k v q d s = t
  have aux : cost h k v q d s ≤ t := by rw [eq]; exact Int.le_refl _
  simp only [cost, Int.max_le] at aux
  simp only [best, Int.max_le]
  omega

theorem optimizer (h k v q d cap : Int) (hc : 0 ≤ cap) :
    let s := choose h k v q d cap
    0 ≤ s ∧ s ≤ cap ∧ ∀ t : Int, 0 ≤ t → t ≤ cap →
      cost h k v q d s ≤ cost h k v q d t ∧
      (cost h k v q d t ≤ cost h k v q d s → s ≤ t) := by
  let m := best h k v q d cap
  unfold choose
  dsimp only
  split
  · rename_i win
    have hm : best h k v q d cap ≤ m := Int.le_refl _
    simp only [best, Int.max_le] at hm
    have pos : 0 < v-d-m ∧ 0 ≤ d+(v-d-m) := by
      change m < cost h k v q d 0 at win
      unfold cost at win
      omega
    have att : cost h k v q d (v-d-m) ≤ m := by
      simp only [cost, Int.max_le]
      omega
    dsimp [m] at att
    refine ⟨by omega, by omega, ?_⟩
    intro t ht ct
    by_cases hi : cost h k v q d t < cost h k v q d 0
    · have := improves h k v q d cap t ht ct hi
      omega
    · omega
  · refine ⟨by omega, hc, ?_⟩
    intro t ht ct
    by_cases hi : cost h k v q d t < cost h k v q d 0
    · have := improves h k v q d cap t ht ct hi
      omega
    · omega


/- Unknown split at fixed total T. Only the receiver's pre-delivery
   demand is bounded. E may be burst + rate * delay. The adversary
   needs only two traces, each concentrated entirely at one home. -/
def blind (r a b s T E : Nat) :=
  min T (min (a-s-r) (min (b+s-r) ((b-r) + (T-E))))

theorem utilization (a b s T E : Nat) (xs zs ys : List (Job r))
    (total : demand xs + demand zs + demand ys = T) (early : demand zs ≤ E) :
    blind r a b s T E ≤ served a b s xs zs ys := by
  have h := delayed a b s xs zs ys
  unfold guarantee at h
  unfold blind
  omega

private theorem endpoints (A B C T E : Nat) :
    min T (min A (min C (B + (T-E)))) =
    min (min A T) (min C (min B (min T E) + (T-E))) := by
  have g : min B (min T E) + (T-E) = min T (B + (T-E)) := by omega
  rw [g]
  omega

theorem attainable (r a b s T E : Nat) :
    ∃ xs zs ys : List (Job r),
      demand xs + demand zs + demand ys = T ∧ demand zs ≤ E ∧
      served a b s xs zs ys = blind r a b s T E := by
  by_cases h : min (a-s-r) T ≤ min (b+s-r) (min (b-r) (min T E) + (T-E))
  · refine ⟨witness r T, witness r 0, witness r 0, ?_⟩
    rw [(hit r T 0).1, (hit r 0 0).1, tight]
    unfold guarantee blind
    rw [endpoints]
    simp only [Nat.min_zero, Nat.add_zero, Nat.zero_add]
    rw [Nat.min_eq_left h]
    simp
  · refine ⟨witness r 0, witness r (min T E), witness r (T-E), ?_⟩
    rw [(hit r 0 0).1, (hit r (min T E) 0).1, (hit r (T-E) 0).1, tight]
    unfold guarantee blind
    rw [endpoints]
    simp only [Nat.min_zero, Nat.add_zero, Nat.zero_add]
    omega

theorem delayPenalty (r a b s T burst rate delay : Nat) :
    let E := burst + rate*delay
    blind r a b s T E - blind r a b s T (burst + rate*(delay+1)) ≤ rate := by
  rw [Nat.mul_succ]
  unfold blind
  omega

#print axioms floor
#print axioms hit
#print axioms delayed
#print axioms tight
#print axioms envelope
#print axioms sharp
#print axioms regroup
#print axioms optimizer
#print axioms utilization
#print axioms attainable
#print axioms delayPenalty
end Delay
