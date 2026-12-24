import Std

/- Per-decision benchmark: both policies start with the same stocks, may
   send once, and face the same credit cut. We score guaranteed FIFO grants,
   using the two-cut formula of Joint.delayedSharp. Decisions are deterministic. -/
namespace Regret

/-- Pre-debit cover a, post-credit cover p. A donor loses its shipment
    immediately, so its early cover is min a p. -/
def service (a p e l : Nat) := min p (min e (min a p) + l)
def effective (a e l : Nat) := min a e + l

theorem cut (a p e l : Nat) :
    service a p e l = min p (effective a e l) := by
  unfold service effective
  omega

theorem reachable (a E L e l : Nat) (he : e ≤ E) (hl : l ≤ L) :
    effective a e l ≤ effective a E L := by unfold effective; omega

/-- Once the capacities are clipped to each reachable peak, the adversary
    can select zero or the peak independently. Intermediate arrivals are
    harmless for this reduction. -/
theorem clip (a p E L e l : Nat) (he : e ≤ E) (hl : l ≤ L) :
    service a p e l = min (min p (effective a E L)) (effective a e l) := by
  rw [cut]
  have := reachable a E L e l he hl
  omega

def score (p q u v : Nat) := min p u + min q v

/-- A hint-free exact formula for the advantage of one rival on the worst trace. -/
theorem advantage (p q x y U V r : Nat) (hx : x ≤ U) (hy : y ≤ V) :
    (∀ u v, u ≤ U → v ≤ V → score x y u v ≤ score p q u v + r) ↔
    (x-p) + (y-q) ≤ r := by
  constructor
  · intro h
    specialize h (if p < x then U else 0) (if q < y then V else 0) (by split <;> omega) (by split <;> omega)
    unfold score at h
    split at h <;> split at h <;> omega
  · intro h u v _ _
    unfold score
    omega

/-- F is the set of attainable clipped covers. X and Y are separate
    optima. A rival may not be able to attain them at the same time. -/
def Within (F : Nat → Nat → Prop) (X Y r : Nat) :=
  ∃ p q, F p q ∧ X ≤ p+r ∧ Y ≤ q+r

def Certified (F : Nat → Nat → Prop) (p q r : Nat) :=
  ∀ x y, F x y → x-p + (y-q) ≤ r

theorem lower {F : Nat → Nat → Prop} {X Y p q r : Nat}
    (left : ∃ y, F X y) (right : ∃ x, F x Y) (chosen : F p q) (h : Certified F p q r) :
    Within F X Y r := by
  obtain ⟨a,ha⟩ := left
  obtain ⟨b,hb⟩ := right
  have h1 := h X a ha
  have h2 := h b Y hb
  exact ⟨p,q,chosen,by omega,by omega⟩

theorem minimax {F : Nat → Nat → Prop} {X Y p q r : Nat}
    (bounds : ∀ x y, F x y → x ≤ X ∧ y ≤ Y)
    (left : ∃ y, F X y) (right : ∃ x, F x Y) (chosen : F p q)
    (l : X ≤ p+r) (g : Y ≤ q+r)
    (minimal : ∀ t, Within F X Y t → r ≤ t) :
    Certified F p q r ∧ (∀ a b t, F a b → Certified F a b t → r ≤ t) ∧
      ∃ x y, F x y ∧ x-p + (y-q) = r := by
  have safe : Certified F p q r := by
    intro x y h
    obtain ⟨hx,hy⟩ := bounds x y h
    by_cases over : r < x-p + (y-q)
    · have fail := minimal (r-1) ⟨x,y,h,by omega,by omega⟩
      omega
    · omega
  refine ⟨safe,fun a b t f h => minimal t (lower left right f h),?_⟩
  obtain ⟨a,ha⟩ := left
  obtain ⟨b,hb⟩ := right
  have h1 := safe X a ha
  have h2 := safe b Y hb
  by_cases c : X-p + (a-q) = r
  · exact ⟨X,a,ha,c⟩
  · by_cases d : b-p + (Y-q) = r
    · exact ⟨b,Y,hb,d⟩
    · have fail := minimal (r-1) ⟨p,q,chosen,by omega,by omega⟩
      omega


/- A one-way transfer moves only surplus, retaining the donor's hold
   on touched coordinates. A and B denote the pre-debit stocks. -/
variable {I : Type}
abbrev Stock (I : Type) := I → Nat

def Legal (a hold send : Stock I) := ∀ i, send i ≤ a i - hold i

def missing (b goal : Stock I) : Stock I := fun i => goal i - b i

theorem smallestVector (a b hold keep goal : Stock I) :
    (∃ s, Legal a hold s ∧ (∀ i, s i + keep i ≤ a i) ∧ (∀ i, goal i ≤ b i + s i)) ↔
    Legal a hold (missing b goal) ∧ ∀ i, missing b goal i + keep i ≤ a i := by
  constructor
  · rintro ⟨s,law,donor,receiver⟩
    constructor <;> intro i <;> specialize law i <;> specialize donor i <;>
      specialize receiver i <;> unfold missing <;> omega
  · rintro ⟨h,fit⟩
    exact ⟨missing b goal,h,fit,fun i => by unfold missing; omega⟩

theorem residual (required : Nat → Stock I) (capacity : Stock I → Nat)
    (inverse : ∀ n b, n ≤ capacity b ↔ ∀ i, required n i ≤ b i)
    (b : Stock I) (limit target r : Nat) (h : target ≤ limit) :
    target ≤ min (capacity b) limit + r ↔ ∀ i, required (target-r) i ≤ b i := by
  rw [← inverse]
  omega

/-- No shipment is attainable, and any other legal action can improve
    only one endpoint. A strict improvement therefore forces direction. -/
theorem direction {F : Nat → Nat → Prop} {X Y a b : Nat}
    (idle : F a b) (one : ∀ p q, F p q → p ≤ a ∨ q ≤ b) :
    Within F X Y (max (X-a) (Y-b)) ∧
    (∀ r, Within F X Y r → min (X-a) (Y-b) ≤ r) ∧
    (∀ p q r, F p q → X ≤ p+r → Y ≤ q+r → r < Y-b → p ≤ a ∧ b < q) := by
  refine ⟨⟨a,b,idle,by omega,by omega⟩,?_,?_⟩
  · rintro r ⟨p,q,h,x,y⟩
    have := one p q h
    omega
  · intro p q r h x y better
    have := one p q h
    omega

theorem staticExact {F : Nat → Nat → Prop} {X Y a b : Nat}
    (one : ∀ p q, F p q → p ≤ a ∨ q ≤ b)
    (bounds : ∀ x y, F x y → x ≤ X ∧ y ≤ Y)
    (left : ∃ y, F X y) (right : ∃ x, F x Y) (r : Nat) :
    Certified F a b r ↔ max (X-a) (Y-b) ≤ r := by
  constructor
  · intro h
    obtain ⟨u,hu⟩ := left
    obtain ⟨v,hv⟩ := right
    have := h X u hu
    have := h v Y hv
    omega
  · intro h p q g
    have := one p q g
    have := bounds p q g
    omega

def search (test : Nat → Bool) (lo hi : Nat) : Nat :=
  if lo < hi then
    let mid := lo + (hi-lo)/2
    if test mid then search test lo mid else search test (mid+1) hi
  else lo
termination_by hi-lo
decreasing_by all_goals omega

theorem firstFeasible (test : Nat → Bool)
    (mono : ∀ x y, x ≤ y → test x = true → test y = true)
    (lo hi : Nat) (valid : lo ≤ hi) (ok : test hi = true)
    (lowerBound : ∀ t, test t = true → lo ≤ t) :
    test (search test lo hi) = true ∧ ∀ t, test t = true → search test lo hi ≤ t := by
  rw [search]
  split
  · let mid := lo + (hi-lo)/2
    dsimp only
    split
    · rename_i found
      exact firstFeasible test mono lo mid (by omega) found lowerBound
    · rename_i no
      have next : ∀ t, test t = true → mid+1 ≤ t := by
        intro t ht
        by_cases l : t ≤ mid
        · exact (no (mono t mid l ht)).elim
        · omega
      exact firstFeasible test mono (mid+1) hi (by omega) ok next
  · have eq : lo = hi := by omega
    exact ⟨eq.symm ▸ ok,lowerBound⟩
termination_by hi-lo
decreasing_by all_goals omega


theorem searchSolves {F : Nat → Nat → Prop} {X Y a b : Nat}
    (idle : F a b) (one : ∀ p q, F p q → p ≤ a ∨ q ≤ b)
    (bounds : ∀ x y, F x y → x ≤ X ∧ y ≤ Y)
    (left : ∃ y, F X y) (right : ∃ x, F x Y)
    (test : Nat → Bool) (spec : ∀ r, test r = true ↔ Within F X Y r) :
    let r := search test (min (X-a) (Y-b)) (max (X-a) (Y-b))
    ∃ p q, F p q ∧ Certified F p q r ∧ (∀ u v t, F u v → Certified F u v t → r ≤ t) ∧
      ∃ x y, F x y ∧ x-p + (y-q) = r := by
  have d := direction (X := X) (Y := Y) idle one
  have mono : ∀ r t, r ≤ t → test r = true → test t = true := by
    intro r t le h
    obtain ⟨p,q,feas,l,g⟩ := (spec r).mp h
    exact (spec t).mpr ⟨p,q,feas,by omega,by omega⟩
  have h := firstFeasible test mono (min (X-a) (Y-b)) (max (X-a) (Y-b)) (by omega)
    ((spec _).mpr d.1) (fun t ht => d.2.1 t ((spec t).mp ht))
  obtain ⟨p,q,feas,l,g⟩ := (spec _).mp h.1
  exact ⟨p,q,feas,minimax bounds left right feas l g (fun t ht => h.2 t ((spec t).mpr ht))⟩

#print axioms cut
#print axioms clip
#print axioms advantage
#print axioms minimax
#print axioms smallestVector
#print axioms residual
#print axioms direction
#print axioms staticExact
#print axioms firstFeasible
#print axioms searchSolves
end Regret
