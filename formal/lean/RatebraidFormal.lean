import Lean

/-!
Exact integer-credit semantics, independent of JVM arithmetic and scheduling.
The unit may be one permit or a fixed number of sub-permit quanta.
The allowance is a cumulative upper bound on eligible refill, not on traffic.
-/

namespace RatebraidFormal

structure Bucket where
  credit : Nat
  spent : Nat
  allowance : Nat

/-- Refill is capped; an admission needs credit; expiry/restart may discard credit. -/
inductive Step (cap unit : Nat) : Bucket → Bucket → Prop
  | refill (s : Bucket) (earned : Nat) :
      Step cap unit s ⟨min cap (s.credit + earned), s.spent, s.allowance + earned⟩
  | admit (s : Bucket) (available : unit ≤ s.credit) :
      Step cap unit s ⟨s.credit - unit, s.spent + unit, s.allowance⟩
  | discard (s : Bucket) (keep : Nat) (conservative : keep ≤ s.credit) :
      Step cap unit s ⟨keep, s.spent, s.allowance⟩

inductive Runs (cap unit : Nat) : Bucket → Bucket → Prop
  | empty (s : Bucket) : Runs cap unit s s
  | more {s t u : Bucket} :
      Step cap unit s t → Runs cap unit t u → Runs cap unit s u

theorem stepConservation {cap unit : Nat} {s t : Bucket}
    (h : Step cap unit s t) :
    t.spent + t.credit + s.allowance ≤ s.spent + s.credit + t.allowance := by
  cases h with
  | refill earned =>
    have hm : min cap (s.credit + earned) ≤ s.credit + earned := Nat.min_le_right _ _
    change s.spent + min cap (s.credit + earned) + s.allowance ≤
      s.spent + s.credit + (s.allowance + earned)
    omega
  | admit available =>
    change s.spent + unit + (s.credit - unit) + s.allowance ≤
      s.spent + s.credit + s.allowance
    omega
  | discard keep conservative =>
    change s.spent + keep + s.allowance ≤ s.spent + s.credit + s.allowance
    omega

theorem stepCap {cap unit : Nat} {s t : Bucket}
    (h : Step cap unit s t) (hc : s.credit ≤ cap) : t.credit ≤ cap := by
  cases h with
  | refill earned => exact Nat.min_le_left _ _
  | admit available =>
    change s.credit - unit ≤ cap
    omega
  | discard keep conservative =>
    change keep ≤ cap
    omega

theorem runConservation {cap unit : Nat} {s t : Bucket}
    (h : Runs cap unit s t) :
    t.spent + t.credit + s.allowance ≤ s.spent + s.credit + t.allowance := by
  induction h with
  | empty s => exact Nat.le_refl _
  | more hstep _ ih =>
    have hs := stepConservation hstep
    omega

theorem runCap {cap unit : Nat} {s t : Bucket}
    (h : Runs cap unit s t) (hc : s.credit ≤ cap) : t.credit ≤ cap := by
  induction h with
  | empty _ => exact hc
  | more hstep _ ih => exact ih (stepCap hstep hc)

/-- For ANY subtrace, spent increase is at most its starting credit plus refill.
    Credit at the subtrace start need not be full or empty. -/
theorem intervalEnvelope {cap unit : Nat} {s t : Bucket}
    (h : Runs cap unit s t) (hc : s.credit ≤ cap) :
    t.spent + s.allowance ≤ s.spent + cap + t.allowance := by
  have hs := runConservation h
  omega

theorem stepCounters {cap unit : Nat} {s t : Bucket}
    (h : Step cap unit s t) :
    s.spent ≤ t.spent ∧ s.allowance ≤ t.allowance := by
  cases h <;> constructor <;> simp <;> omega

theorem runCounters {cap unit : Nat} {s t : Bucket}
    (h : Runs cap unit s t) :
    s.spent ≤ t.spent ∧ s.allowance ≤ t.allowance := by
  induction h with
  | empty _ => exact ⟨Nat.le_refl _, Nat.le_refl _⟩
  | more hstep _ ih =>
    have hs := stepCounters hstep
    exact ⟨Nat.le_trans hs.1 ih.1, Nat.le_trans hs.2 ih.2⟩

theorem intervalDifference {cap unit : Nat} {s t : Bucket}
    (h : Runs cap unit s t) (hc : s.credit ≤ cap) :
    t.spent - s.spent ≤ cap + (t.allowance - s.allowance) := by
  have he := intervalEnvelope h hc
  have hm := runCounters h
  omega

/-- Cumulative allowance may itself be capped by a static entitlement schedule. -/
theorem constantRateEnvelope {cap unit rate elapsed : Nat} {s t : Bucket}
    (h : Runs cap unit s t) (hc : s.credit ≤ cap)
    (hr : t.allowance - s.allowance ≤ rate * elapsed) :
    t.spent - s.spent ≤ cap + rate * elapsed := by
  have he := intervalDifference h hc
  omega

/-! Atomic composition is a pure snapshot transition. Locking/refinement is separate. -/

noncomputable def transaction {Id : Type} (selected : Id → Prop)
    (credit : Id → Nat) (unit : Nat) : Bool × (Id → Nat) := by
  classical
  exact if ∀ i, selected i → unit ≤ credit i
    then (true, fun i => if selected i then credit i - unit else credit i)
    else (false, credit)

theorem compositionCommit {Id : Type} (selected : Id → Prop)
    (credit : Id → Nat) (unit : Nat)
    (h : ∀ i, selected i → unit ≤ credit i) (i : Id) (hi : selected i) :
    (transaction selected credit unit).1 = true ∧
    (transaction selected credit unit).2 i + unit = credit i := by
  classical
  unfold transaction
  rw [if_pos h]
  simp only [if_pos hi]
  exact ⟨True.intro, Nat.sub_add_cancel (h i hi)⟩

theorem compositionUntouched {Id : Type} (selected : Id → Prop)
    (credit : Id → Nat) (unit : Nat)
    (i : Id) (hi : ¬ selected i) :
    (transaction selected credit unit).2 i = credit i := by
  classical
  unfold transaction
  by_cases h : ∀ j, selected j → unit ≤ credit j
  · rw [if_pos h]
    simp [hi]
  · rw [if_neg h]

theorem compositionReject {Id : Type} (selected : Id → Prop)
    (credit : Id → Nat) (unit : Nat)
    (h : ¬ ∀ i, selected i → unit ≤ credit i) :
    transaction selected credit unit = (false, credit) := by
  classical
  simp [transaction, h]

/-! Sketch debt: each write is a max; recovering a lower bound from row minima. -/

def rowMin (head : Nat) (rows : List Nat) : Nat :=
  rows.foldl min head

theorem rowMinimumLowerBound (debt head : Nat) (rows : List Nat)
    (hh : debt ≤ head) (hr : ∀ x ∈ rows, debt ≤ x) :
    debt ≤ rowMin head rows := by
  induction rows generalizing head with
  | nil => exact hh
  | cons x xs ih =>
    have hx := hr x (by simp)
    have ht : ∀ y ∈ xs, debt ≤ y := by
      intro y hy
      exact hr y (by simp [hy])
    have hm : debt ≤ min head x := by
      rw [Nat.min_def]
      split <;> omega
    change debt ≤ rowMin (min head x) xs
    exact ih (min head x) hm ht

theorem mirrorPreservesOwnDebt (existing committed : Nat) :
    committed ≤ max existing committed := Nat.le_max_right _ _

theorem collisionCannotReduceDebt (existing otherWrite : Nat) :
    existing ≤ max existing otherWrite := Nat.le_max_left _ _

theorem debtRebaseMonotone {shadow estimate elapsed : Nat}
    (h : shadow ≤ estimate) : shadow - elapsed ≤ estimate - elapsed := by omega

theorem conservativeDecision {shadow estimate unit cap : Nat}
    (h : shadow ≤ estimate) (allowed : estimate + unit ≤ cap) :
    shadow + unit ≤ cap := by omega

/-! Finite sums for arbitrary numbers of static regions or escrow workers. -/

def total : List Nat → Nat
  | [] => 0
  | x :: xs => x + total xs

def pairedTotal : List (Nat × Nat) → Nat × Nat
  | [] => (0, 0)
  | (x, y) :: xs =>
      let rest := pairedTotal xs
      (x + rest.1, y + rest.2)

theorem sumDominance (pairs : List (Nat × Nat))
    (h : ∀ p ∈ pairs, p.1 ≤ p.2) :
    (pairedTotal pairs).1 ≤ (pairedTotal pairs).2 := by
  induction pairs with
  | nil => exact Nat.le_refl _
  | cons p ps ih =>
    rcases p with ⟨x, y⟩
    have hh := h (x, y) (by simp)
    have ht : ∀ p ∈ ps, p.1 ≤ p.2 := by
      intro p hp
      exact h p (by simp [hp])
    have hs := ih ht
    simp only [pairedTotal]
    omega

/-- The list of pairs contains (actual spend, permitted burst + refill) per region.
    A partition's combined bound must be no larger than the global allowance. -/
theorem partitionEnvelope (pairs : List (Nat × Nat)) (globalAllowance : Nat)
    (localSafe : ∀ p ∈ pairs, p.1 ≤ p.2)
    (partitionSafe : (pairedTotal pairs).2 ≤ globalAllowance) :
    (pairedTotal pairs).1 ≤ globalAllowance :=
  Nat.le_trans (sumDominance pairs localSafe) partitionSafe

/-- Floors never create quota: integer allocations computed by division satisfy
    the same bound provided the apportioned numerators sum to the original. -/
theorem twoWayFloor (x y scale : Nat) (positive : 0 < scale) :
    x / scale + y / scale ≤ (x + y) / scale := by
  have hx := Nat.mod_add_div x scale
  have hy := Nat.mod_add_div y scale
  apply (Nat.le_div_iff_mul_le positive).2
  rw [Nat.add_mul, Nat.mul_comm (x / scale), Nat.mul_comm (y / scale)]
  omega

/-! Parent domination for an exact, fully subpartitioned bucket. -/

theorem cappedRefillDominates {p a b bp ba bb rp ra rb : Nat}
    (hcredit : a + b ≤ p) (hcaps : ba + bb ≤ bp)
    (hrates : ra + rb ≤ rp) :
    min ba (a + ra) + min bb (b + rb) ≤ min bp (p + rp) := by
  have ha1 := Nat.min_le_left ba (a + ra)
  have hb1 := Nat.min_le_left bb (b + rb)
  have ha2 := Nat.min_le_right ba (a + ra)
  have hb2 := Nat.min_le_right bb (b + rb)
  rw [Nat.min_def]
  split <;> omega

theorem parentCanAdmitLeft {p a b unit : Nat}
    (hcredit : a + b ≤ p) (ha : unit ≤ a) :
    unit ≤ p ∧ (a - unit) + b ≤ p - unit := by omega

theorem parentCanAdmitRight {p a b unit : Nat}
    (hcredit : a + b ≤ p) (hb : unit ≤ b) :
    unit ≤ p ∧ a + (b - unit) ≤ p - unit := by omega

/-! Escrow conservation: a transfer or cap reallocation cannot create credit. -/

theorem transferConservation {donor receiver amount : Nat}
    (h : amount ≤ donor) :
    (donor - amount) + (receiver + amount) = donor + receiver := by omega

theorem transferFits {receiver amount cap : Nat}
    (h : amount ≤ cap - receiver) (hc : receiver ≤ cap) :
    receiver + amount ≤ cap := by omega

/-- A sibling top-up follows the mandatory debit. Natural subtraction
truncates negative headroom to zero, which fails the positive transfer guard. -/
theorem siblingTopUp {unit limit donor receiver dcap rcap amount : Nat}
    (hu : 0 < unit) (hc : receiver ≤ rcap) (hd : donor ≤ dcap)
    (hm : amount = min (min limit (rcap - receiver)) (donor - max unit (dcap - dcap / 2)))
    (ht : unit ≤ amount) :
    (donor - amount) + (receiver + amount) = donor + receiver ∧
    receiver + amount ≤ rcap ∧ amount ≤ limit ∧
    unit ≤ donor - amount ∧ dcap ≤ 2 * (donor - amount) ∧ donor - amount ≤ dcap := by
  omega

theorem capShrinkConservation (credit cap : Nat) :
    min credit cap + (credit - min credit cap) = credit := by
  have h := Nat.min_le_left credit cap
  omega

theorem sufficientHeadroom {credit surplus cap : Nat}
    (h : credit + surplus ≤ cap) : surplus ≤ cap - credit := by omega

/-- Rate/cap allocation is represented with integer numerators. No nonlinear
    division is needed for the conservation law; rounding is a separate step. -/
theorem reserveAllocation (n burst scale : Nat) (h : n ≤ burst) :
    n * scale + (burst - n) * scale = burst * scale := by
  rw [← Nat.add_mul]
  have he : n + (burst - n) = burst := by omega
  rw [he]

/-- Arbitrary mixtures of a reserve and a workload vector preserve the total;
    this two-coordinate form is the distributive identity used by the allocator. -/
theorem scaledMixture (reserve dynamic p q : Nat) :
    (reserve + dynamic * p) + (reserve + dynamic * q) =
      2 * reserve + dynamic * (p + q) := by
  rw [Nat.mul_add]
  omega

/-- Affine allocation over an arbitrary number of workers. -/
theorem affineTotal (xs : List Nat) (base weight : Nat) :
    total (xs.map (fun x => base + weight * x)) =
      xs.length * base + weight * total xs := by
  induction xs with
  | nil => simp [total]
  | cons x xs ih =>
    simp only [List.map_cons, total, List.length_cons, ih,
      Nat.add_mul, Nat.mul_add, Nat.one_mul]
    omega

theorem proportionalAllocation (counts : List Nat) (burst : Nat)
    (h : counts.length ≤ burst) :
    total (counts.map (fun c => total counts + (burst - counts.length) * c)) =
      burst * total counts := by
  rw [affineTotal]
  exact reserveAllocation counts.length burst (total counts) h

theorem workerDeficitBound (n burst samples count : Nat)
    (hn : 0 < n) (hb : n ≤ burst) (hc : count ≤ samples) :
    burst * count - (samples + (burst - n) * count) ≤ (n - 1) * count := by
  have h1 := reserveAllocation n burst count hb
  have h2 := reserveAllocation 1 n count (by omega)
  simp only [Nat.one_mul] at h2
  omega

theorem totalMember (xs : List Nat) (x : Nat) (h : x ∈ xs) :
    x ≤ total xs := by
  induction xs with
  | nil => simp at h
  | cons a as ih =>
    simp only [List.mem_cons] at h
    rcases h with he | ht
    · subst x
      simp [total]
    · have hh := ih ht
      change x ≤ a + total as
      omega

theorem totalMapLe (xs : List Nat) (f g : Nat → Nat)
    (h : ∀ x ∈ xs, f x ≤ g x) :
    total (xs.map f) ≤ total (xs.map g) := by
  induction xs with
  | nil => exact Nat.le_refl _
  | cons x xs ih =>
    have hh := h x (by simp)
    have ht : ∀ y ∈ xs, f y ≤ g y := by
      intro y hy
      exact h y (by simp [hy])
    have hs := ih ht
    simp only [List.map_cons, total]
    omega

theorem weightedTotal (xs : List Nat) (weight : Nat) :
    total (xs.map (fun x => weight * x)) = weight * total xs := by
  induction xs with
  | nil => simp [total]
  | cons x xs ih => simp [total, ih, Nat.mul_add]

/-- In a common denominator burst * total counts, the sum of positive
    allocation shortfalls is at most (n-1) * total counts. For positive
    burst and sample count this yields the stationary fluid mismatch bound
    (n-1)/burst. The theorem does not assume any stochastic distribution. -/
theorem proportionalDeficit (counts : List Nat) (burst : Nat)
    (hn : 0 < counts.length) (hb : counts.length ≤ burst) :
    total (counts.map (fun c =>
      burst * c - (total counts + (burst - counts.length) * c))) ≤
        (counts.length - 1) * total counts := by
  calc
    _ ≤ total (counts.map (fun c => (counts.length - 1) * c)) :=
      totalMapLe counts _ _ (by
        intro c hc
        exact workerDeficitBound counts.length burst (total counts) c hn hb
          (totalMember counts c hc))
    _ = _ := weightedTotal counts (counts.length - 1)


/-- When an integer virtual-time ledger becomes full at a fractional
    position, anchoring the next debt at the ceiling (not the floor)
    cannot credit any fraction earned before saturation. Quantities on
    the right use the common denominator scale. -/
theorem ceilingAnchor (q r unit scale : Nat) (hr : r < scale) :
    q * scale + r + unit * scale ≤
      (q + (if r = 0 then 0 else 1) + unit) * scale := by
  by_cases h : r = 0
  · simp [h, Nat.add_mul]
  · simp only [if_neg h, Nat.add_mul, Nat.one_mul]
    omega

/-- A full donor of cap d exchanges its allocation with a smaller borrower
    of cap b and current balance c. Move exactly d-b credit. The donor
    ends full under b, the borrower's new balance fits d, and totals hold. -/
theorem fullOwnerExchange (d b c donorRate borrowerRate : Nat)
    (ordered : b ≤ d) (fits : c ≤ b) :
    d - (d - b) = b ∧ c + (d - b) ≤ d ∧
    (d - (d - b)) + (c + (d - b)) = d + c ∧
    b + d = d + b ∧ borrowerRate + donorRate = donorRate + borrowerRate := by
  omega

/-- At grant replacement the virtual origin can be moved to dominate
    all old cells (including one quantum of ceiling slack). Every cold
    recovery starts at exactly the new empty floor, even for a shrink. -/
theorem grantResetFloor (clock oldCap newCap cell : Nat)
    (bounded : cell ≤ clock + oldCap + 1) :
    let origin := clock + (oldCap + 1 - newCap)
    max cell (origin + newCap) = origin + newCap := by
  dsimp
  omega

/-- Compare a keyed timestamp as a whole/residue pair. The Java min/max
    comparisons are comparisons in exact sub-nano-permit units. -/
theorem timestampOrder (a b r s : Nat) (hr : r < 1000000000) (hs : s < 1000000000) :
    (a < b ∨ (a = b ∧ r < s)) ↔
    a * 1000000000 + r < b * 1000000000 + s := by omega

/-- Exact integer retry: the returned delay is sufficient and every shorter
    delay leaves a positive deficit. -/
theorem retryMinimal (missing rate : Nat) (hm : 0 < missing) (hr : 0 < rate) :
    let delay := 1 + (missing - 1) / rate
    missing ≤ delay * rate ∧ ∀ d < delay, d * rate < missing := by
  dsimp
  constructor
  · have h := (Nat.div_lt_iff_lt_mul hr).mp
      (show (missing - 1) / rate < 1 + (missing - 1) / rate by omega)
    omega
  · intro d hd
    have h := (Nat.le_div_iff_mul_le hr).mp
      (show d ≤ (missing - 1) / rate by omega)
    omega

/-- Any finite list of child numerators represented on a common denominator.
    Use once for scaled rates and once for scaled integer bursts. -/
theorem compiledFloors (xs : List Nat) (parent scale : Nat)
    (hs : 0 < scale) (covers : xs.sum ≤ parent) :
    (xs.map (fun x => x / scale)).sum ≤ parent / scale := by
  suffices (xs.map (fun x => x / scale)).sum ≤ xs.sum / scale from
    Nat.le_trans this ((Nat.le_div_iff_mul_le hs).mpr
      (Nat.le_trans (Nat.div_mul_le_self _ _) covers))
  clear covers
  induction xs with
  | nil => simp
  | cons a xs ih =>
    simp only [List.map_cons, List.sum_cons]
    exact Nat.le_trans (Nat.add_le_add_left ih _) (twoWayFloor a xs.sum scale hs)

/-- The physical child buckets can have distinct capacities and rates.
    For every interval, their admitted sum is dominated by the parent. -/
theorem compiledEnvelope (charges caps rates : List Nat) (cap rate dt : Nat)
    (safe : charges.sum ≤ caps.sum + rates.sum * dt)
    (hc : caps.sum ≤ cap) (hr : rates.sum ≤ rate) :
    charges.sum ≤ cap + rate * dt :=
  Nat.le_trans safe (Nat.add_le_add hc (Nat.mul_le_mul_right dt hr))

#print axioms timestampOrder
#print axioms retryMinimal
#print axioms compiledFloors
#print axioms compiledEnvelope

#print axioms stepConservation
#print axioms stepCap
#print axioms runConservation
#print axioms runCap
#print axioms intervalEnvelope
#print axioms stepCounters
#print axioms runCounters
#print axioms intervalDifference
#print axioms constantRateEnvelope
#print axioms compositionCommit
#print axioms compositionUntouched
#print axioms compositionReject
#print axioms rowMinimumLowerBound
#print axioms mirrorPreservesOwnDebt
#print axioms collisionCannotReduceDebt
#print axioms debtRebaseMonotone
#print axioms conservativeDecision
#print axioms sumDominance
#print axioms partitionEnvelope
#print axioms twoWayFloor
#print axioms cappedRefillDominates
#print axioms parentCanAdmitLeft
#print axioms parentCanAdmitRight
#print axioms transferConservation
#print axioms transferFits
#print axioms siblingTopUp
#print axioms capShrinkConservation
#print axioms sufficientHeadroom
#print axioms reserveAllocation
#print axioms scaledMixture
#print axioms affineTotal
#print axioms proportionalAllocation
#print axioms workerDeficitBound
#print axioms totalMember
#print axioms totalMapLe
#print axioms weightedTotal
#print axioms proportionalDeficit
#print axioms ceilingAnchor
#print axioms fullOwnerExchange
#print axioms grantResetFloor

/-- A static pinned denial uses a deficit in units of 10^-18 permits, including
    both signed residue contributions. A successful reader observes the maximum
    elapsed time before the first affordable instant. Its remaining wait agrees
    exactly with recomputing the integer retry after the deferred refill. -/
theorem pinnedRetry (missing rate elapsed : Nat) (hm : 0 < missing) (hr : 0 < rate)
    (inside : elapsed < 1 + (missing - 1) / rate) :
    let remaining := missing - elapsed * rate
    0 < remaining ∧
      1 + (remaining - 1) / rate = (1 + (missing - 1) / rate) - elapsed := by
  have before := (retryMinimal missing rate hm hr).2 elapsed inside
  have pos : 0 < missing - elapsed * rate := by omega
  have orig := retryMinimal missing rate hm hr
  have rest := retryMinimal (missing - elapsed * rate) rate pos hr
  let d := 1 + (missing - 1) / rate
  let r := 1 + (missing - elapsed * rate - 1) / rate
  change 0 < missing - elapsed * rate ∧ r = d - elapsed
  refine ⟨pos, ?_⟩
  apply Nat.le_antisymm
  · apply Nat.le_of_not_lt
    intro bad
    have short := rest.2 (d - elapsed) bad
    have enough : missing ≤ d * rate := orig.1
    have split : d * rate = (d - elapsed) * rate + elapsed * rate := by
      rw [← Nat.add_mul, Nat.sub_add_cancel (Nat.le_of_lt inside)]
    omega
  · apply Nat.le_of_not_lt
    intro bad
    have shorter : r + elapsed < d := by omega
    have short := orig.2 (r + elapsed) shorter
    rw [Nat.add_mul] at short
    have enough : missing - elapsed * rate ≤ r * rate := rest.1
    omega

/-- Refill observed by an in-window reader cannot saturate a bucket of
    capacity at least one permit. Folding that refill into the next locked
    operation preserves credit, even if that operation reaches saturation. -/
theorem pinnedDrain (credit unit cap rate elapsed later : Nat)
    (low : credit < unit) (fits : unit ≤ cap) (hr : 0 < rate)
    (inside : elapsed < 1 + (unit - credit - 1) / rate) :
    credit + elapsed * rate < unit ∧
    min cap (min cap (credit + elapsed * rate) + later * rate) =
      min cap (credit + (elapsed + later) * rate) := by
  have short := (retryMinimal (unit - credit) rate (by omega) hr).2 elapsed inside
  have h : credit + elapsed * rate < unit := by omega
  refine ⟨h, ?_⟩
  rw [Nat.min_eq_right (by omega : credit + elapsed * rate ≤ cap), Nat.add_mul, Nat.add_assoc]

/-- The successful forward CAS adds two nonnegative signed longs. Its strict
    precondition keeps the result below the wait and away from the closed tag. -/
theorem pinnedCursor (seen step delay : Nat) (active : seen < delay)
    (short : step < delay - seen) (bound : delay ≤ 1000000000000000000) :
    seen + step < delay ∧ seen + step < 9223372036854775807 ∧
      0 < delay - seen - step ∧ delay - seen - step = delay - (seen + step) := by
  omega

#print axioms pinnedRetry
#print axioms pinnedDrain
#print axioms pinnedCursor

/-- Rank CLOSED by delay, above every live offset. Count successful cursor
    writes on one object. No constructor writes to a closed certificate. -/
inductive CursorWrites (delay : Nat) : Nat → Nat → Nat → Prop
  | stop {atRank : Nat} (bound : atRank ≤ delay) : CursorWrites delay atRank atRank 0
  | advance {start step last count : Nat} (positive : 0 < step)
      (inside : start + step < delay)
      (tail : CursorWrites delay (start + step) last count) :
      CursorWrites delay start last (count + 1)
  | close {start : Nat} (live : start < delay) : CursorWrites delay start delay 1

/-- There is no ABA on a published object, including after it is sealed. -/
theorem cursorMonotone {delay first last count : Nat}
    (writes : CursorWrites delay first last count) :
    first + count ≤ last ∧ last ≤ delay := by
  induction writes with
  | stop bound => omega
  | advance positive _ _ ih => omega
  | close live => omega

/-- Each failed strong CAS implies a nonempty interval of competing writes
    from that read to the next. This counts arbitrary finite retry prefixes. -/
inductive FailedAttempts (delay : Nat) : Nat → Nat → Prop
  | stop {seen : Nat} (bound : seen ≤ delay) : FailedAttempts delay seen 0
  | lost {seen nextSeen count more : Nat}
      (writes : CursorWrites delay seen nextSeen (count + 1))
      (tail : FailedAttempts delay nextSeen more) :
      FailedAttempts delay seen (more + 1)

/-- No infinite failed-CAS loop on one certificate. This is a progress
    bound on the probe only. Falling back can require a blocking lock. -/
theorem pinnedProbeProgress {delay seen failures : Nat}
    (trace : FailedAttempts delay seen failures) :
    seen + failures ≤ delay := by
  induction trace with
  | stop bound => omega
  | lost writes _ ih =>
    have advance := cursorMonotone writes
    omega

#print axioms cursorMonotone
#print axioms pinnedProbeProgress

/-- An integral-period schedule encodes debt in elapsed nanoseconds.
    H is burst times period. Read the clock after the schedule. -/
def scheduleCredit (h finish now : Nat) : Nat := h - (finish - now)

theorem scheduleRefill {h finish now later : Nat}
    (bounded : finish ≤ now + h) (forward : now ≤ later) :
    scheduleCredit h finish later =
      min h (scheduleCredit h finish now + (later - now)) := by
  unfold scheduleCredit
  omega

/-- A successful comparison consumes exactly one permit in the original
    conservation relation. Strict growth also rules out ABA in logical time. -/
theorem scheduleGrant {h finish now period spent allowance : Nat}
    (positive : 0 < period) (fits : period ≤ h) (eligible : finish - now ≤ h - period) :
    finish < max finish now + period ∧ max finish now + period ≤ now + h ∧
    Step h period ⟨scheduleCredit h finish now, spent, allowance⟩
      ⟨scheduleCredit h (max finish now + period) now, spent + period, allowance⟩ := by
  have cost : scheduleCredit h (max finish now + period) now =
      scheduleCredit h finish now - period := by
    unfold scheduleCredit
    omega
  refine ⟨by omega, by omega, ?_⟩
  rw [cost]
  apply Step.admit
  change period ≤ scheduleCredit h finish now
  unfold scheduleCredit
  omega

/-- The read-only retry is the first eligible tick if there are no other grants. -/
theorem scheduleRetry {h finish now period : Nat}
    (positive : 0 < period) (fits : period ≤ h) (denied : h - period < finish - now) :
    ∀ delay, period ≤ scheduleCredit h finish (now + delay) ↔
      finish - now - (h - period) ≤ delay := by
  intro delay
  unfold scheduleCredit
  omega

/-- If the observed schedule still denies at sample time, no first competing
    grant was eligible in the intervening monotone-clock interval. -/
theorem scheduleReadOnly {h finish now period earlier : Nat}
    (denied : h - period < finish - now) (before : earlier ≤ now) :
    ¬ (finish - earlier ≤ h - period) := by
  omega

#print axioms scheduleRefill
#print axioms scheduleGrant
#print axioms scheduleRetry
#print axioms scheduleReadOnly

/-- Both arguments are pre-clamp balances after earning for one common interval.
    Each lane has first claim on its own refill. -/
def reclaimed (cap peerCap own peer : Nat) : Nat :=
  min cap (own + (peer - peerCap))

theorem reclaimReserve (a b x y : Nat) :
    min a x ≤ reclaimed a b x y ∧ reclaimed a b x y ≤ a := by
  unfold reclaimed
  omega

/-- The joint balance is precisely an ordinary capped refill, including
    when both lanes overflow or neither overflows. -/
theorem reclaimSum (a b x y : Nat) :
    reclaimed a b x y + reclaimed b a y x = min (a+b) (x+y) := by
  unfold reclaimed
  omega

/-- The implementation retires outstanding debt only, and clips the peer's
    surplus at a bound at least as large as this lane's capacity. -/
theorem reclaimDebt (a b x y bound : Nat) (fits : a ≤ bound) :
    a - ((a - x) - min bound (y - b)) = reclaimed a b x y := by
  unfold reclaimed
  omega

theorem reclaimKernel (a b x y dx dy unit spent allowance : Nat) :
    Step (a+b) unit ⟨x+y, spent, allowance⟩
      ⟨reclaimed a b (x+dx) (y+dy) + reclaimed b a (y+dy) (x+dx), spent, allowance+(dx+dy)⟩ := by
  rw [reclaimSum, show x + dx + (y + dy) = x + y + (dx + dy) by omega]
  exact Step.refill _ _

/-- A successful source-and-lane commit lifts to a single joint debit.
    Atomic rejection is already covered by compositionReject. -/
theorem reclaimDebit (a b x y unit spent allowance : Nat) (enough : unit ≤ x) :
    Step (a+b) unit ⟨x+y, spent, allowance⟩ ⟨x-unit+y, spent+unit, allowance⟩ := by
  rw [show x - unit + y = x + y - unit by omega]
  apply Step.admit
  change unit ≤ x + y
  omega

theorem reclaimThreshold (missing rate d : Nat) (hm : 0 < missing) (hr : 0 < rate) :
    missing ≤ d * rate ↔ 1 + (missing - 1) / rate ≤ d := by
  have t : (missing - 1) / rate < d ↔ missing - 1 < d * rate := Nat.div_lt_iff_lt_mul hr
  omega

/-- First available opportunity with no intervening debit. The combined
    branch must pay the peer's entire debt before using its excess. -/
theorem reclaimRetry (missing peerDebt rate peerRate d : Nat)
    (hm : 0 < missing) (hr : 0 < rate) :
    missing ≤ d*rate + (d*peerRate - peerDebt) ↔
      min (1 + (missing - 1) / rate)
          (1 + (missing + peerDebt - 1) / (rate + peerRate)) ≤ d := by
  have lone := reclaimThreshold missing rate d hm hr
  have both := reclaimThreshold (missing + peerDebt) (rate + peerRate) d (by omega) (by omega)
  rw [Nat.mul_add] at both
  omega

#print axioms reclaimReserve
#print axioms reclaimSum
#print axioms reclaimDebt
#print axioms reclaimKernel
#print axioms reclaimDebit
#print axioms reclaimThreshold
#print axioms reclaimRetry

/-- On a grant, a sample from before the latest schedule read may be
    linearized at the later of the sample and the last accepted grant.
    Rejecting on such a sample would be wrong and requires a fresh clock. -/
theorem scheduleOptimistic {h finish sample last period : Nat}
    (ordered : last ≤ finish) (fits : finish - sample ≤ h - period) :
    finish - max last sample ≤ h - period ∧
      max finish sample + period = max finish (max last sample) + period := by
  omega

#print axioms scheduleOptimistic

/-- An integral per-second rate produces a whole number of nano-permits
    per tick. The previous sub-unit remainder is unchanged. -/
theorem integralAdvance (elapsed rate remainder : Nat)
    (timeBound : elapsed ≤ 1000000000) (rateBound : rate ≤ 1000000000)
    (normalized : remainder < 1000000000) :
    (elapsed * (rate * 1000000000) + remainder) / 1000000000 = elapsed * rate ∧
    (elapsed * (rate * 1000000000) + remainder) % 1000000000 = remainder ∧
    elapsed * rate ≤ 1000000000000000000 := by
  rw [← Nat.mul_assoc]
  have bound := Nat.mul_le_mul timeBound rateBound
  omega

/-- Packing a timestamp and two observation fields cannot alias a different
    cell or field. Rebase visits field zero only. -/
theorem fixedCellIndex (a b i j : Nat) (hi : i < 3) (hj : j < 3) :
    3 * a + i = 3 * b + j ↔ a = b ∧ i = j := by
  omega

#print axioms integralAdvance
#print axioms fixedCellIndex

/-! Incremental two-budget specialization. A local answer is either a retry
    duration, zero for admission, or -1 for a fresh slow-path decision. -/

def localAnswer (localRetry : Int) (keyed : Nat) : Int :=
  if keyed > 0 then max (keyed : Int) localRetry else localRetry

/-- The general mandatory fold starts at zero, records positive retries
    and defers an unresolved route only in the absence of a rejection. -/
theorem pairFold (r : Int) (k : Nat) (valid : -1 ≤ r) :
    localAnswer r k =
      (if max (max 0 r) (k : Int) > 0 then max (max 0 r) (k : Int)
       else if r = -1 then -1 else 0) := by
  unfold localAnswer
  split <;> split <;> first | omega | split <;> omega

theorem pairDecision (r : Int) (k : Nat) (valid : -1 ≤ r) :
    (localAnswer r k = 0 ↔ r = 0 ∧ k = 0) ∧
    (localAnswer r k = -1 ↔ r = -1 ∧ k = 0) ∧
    (localAnswer r k > 0 ↔ r > 0 ∨ k > 0) := by
  unfold localAnswer
  split <;> constructor <;> try constructor <;> omega

/-- Amounts after clock settlement. Peer credit excludes the reservation.
    A local decision has held = 0. Denial refunds only the reservation. -/
def settlePair (unit own peer held account : Nat) : Nat × Nat × Nat :=
  if unit ≤ own + held ∧ unit ≤ account then
    (own + held - unit, peer, account - unit)
  else (own, peer + held, account)

/-- Debit exactly one unit from each eligible budget or leave both intact.
    This accounts for concurrent donor spending in the current peer balance. -/
theorem pairAtomic (unit own peer held account : Nat) :
    let out := settlePair unit own peer held account
    let charged := if unit ≤ own + held ∧ unit ≤ account then unit else 0
    out.1 + out.2.1 + charged = own + peer + held ∧
    out.2.2 + charged = account ∧
    (charged = 0 → out.1 + out.2.1 = own + peer + held ∧ out.2.2 = account) := by
  by_cases h : unit ≤ own + held ∧ unit ≤ account
  · simp [settlePair, h] <;> omega
  · simp [settlePair, h] <;> omega

/-- Reclaim may reserve at most the deficit plus local headroom after
    consumption. A rejected decision must have room to restore the loan. -/
theorem pairCaps (unit own peer held account ownCap peerCap : Nat)
    (ho : own ≤ ownCap) (hp : peer + held ≤ peerCap)
    (bound : own + held ≤ ownCap + unit) :
    let out := settlePair unit own peer held account
    out.1 ≤ ownCap ∧ out.2.1 ≤ peerCap ∧ out.2.2 ≤ account := by
  by_cases h : unit ≤ own + held ∧ unit ≤ account
  · simp [settlePair, h] <;> omega
  · simp [settlePair, h] <;> omega

/-- Local miss changes no balance. A fallback may observe intervening
    spending and refill. Only the second snapshot can authorize its debit. -/
theorem pairAcrossRetry (unit initialR initialA earnedR earnedA spentR spentA
    own peer held account : Nat)
    (routeBound : own + peer + held + spentR ≤ initialR + earnedR)
    (accountBound : account + spentA ≤ initialA + earnedA) :
    let out := settlePair unit own peer held account
    let charged := if unit ≤ own + held ∧ unit ≤ account then unit else 0
    out.1 + out.2.1 + spentR + charged ≤ initialR + earnedR ∧
    out.2.2 + spentA + charged ≤ initialA + earnedA := by
  have safe := pairAtomic unit own peer held account
  dsimp only at safe ⊢
  omega

/-- Connect the fast Java guard to the ledger model. Inputs are the
    settled, spendable credits, which may underestimate a cold key.
    Unresolved requests must release both locks and take fresh snapshots. -/
theorem pairLocalRefinement (unit own peer account k : Nat) (r : Int)
    (resolved : 0 ≤ r) (hr : r = 0 ↔ unit ≤ own) (hk : k = 0 ↔ unit ≤ account) :
    settlePair unit own peer 0 account =
      if localAnswer r k = 0 then (own - unit, peer, account - unit)
      else (own, peer, account) := by
  have result := (pairDecision r k (by omega)).1
  simp [settlePair, result, hr, hk]

/-- Each visit takes at most the remaining target. This supplies the
    headroom hypothesis for pairCaps when a borrower needs a loan. -/
theorem pairLoanBound (unit own cap limit previous donor : Nat)
    (short : own < unit)
    (priorBound : previous ≤ unit - own + min limit cap) :
    own + (previous + min (unit - own + min limit cap - previous) donor) ≤ cap + unit := by
  omega

#print axioms pairLocalRefinement
#print axioms pairLoanBound
#print axioms pairFold
#print axioms pairDecision
#print axioms pairAtomic
#print axioms pairCaps
#print axioms pairAcrossRetry

end RatebraidFormal
