import Lean

/-!
Abstract per-key protocol, measured in the smallest time-credit units.
B is an integral burst, U the debit, E a bound on upward rounding error.
All candidate sets and the grant are fixed for the overload result.
-/
namespace RatebraidFormal.Packed

structure State where
  debt : Nat
  upper : Nat
  count : Nat
  spent : Nat
  earned : Nat

def Safe (B U E : Nat) (s : State) : Prop :=
  s.debt ≤ s.upper ∧ s.upper ≤ s.debt + E ∧ s.debt ≤ B*U ∧
  s.debt ≤ s.count*U

/-- A count tracks consecutive debits from a fully repaid anchor.
    A cold grant already owing debt starts with count B. -/
def Fit (B U : Nat) (s : State) : Prop :=
  s.upper + U ≤ B*U ∨ s.count < B

theorem valid {B U E : Nat} {s : State} (hs : Safe B U E s) (f : Fit B U s) :
    s.debt + U ≤ B*U := by
  obtain ⟨a,_,_,b⟩ := hs
  rcases f with h | h
  · omega
  · have p := Nat.mul_le_mul_right U (show s.count + 1 ≤ B by omega)
    rw [Nat.add_mul, Nat.one_mul] at p
    omega

/-- The grid is aligned to the debit, so continuing a busy chain
    needs no fresh rounding. A cold floor or fresh anchor can round up. -/
inductive Step (B U E : Nat) : State → State → Prop
  | deny (s : State) : Step B U E s s
  | age (s : State) (d : Nat) :
      Step B U E s ⟨s.debt - d,s.upper - d,s.count,s.spent,s.earned + d⟩
  | expire (s : State) (empty : s.upper = 0) :
      Step B U E s { s with count := 0 }
  | admit (s : State) (f : Fit B U s) (r : Nat)
      (round : r = 0 ∨ (s.debt = s.upper ∧ r ≤ E)) :
      Step B U E s ⟨s.debt + U, s.upper + U + r, min B (s.count + 1),
        s.spent + U, s.earned⟩

theorem tickAligned (t k U : Nat) : t*k + U*k = (t+U)*k := by
  rw [Nat.add_mul]

theorem roundedAnchor (n q : Nat) (pos : 0 < q) :
    n ≤ ((n + q - 1) / q) * q ∧ ((n + q - 1) / q) * q < n + q := by
  have h := Nat.mod_add_div (n+q-1) q
  rw [Nat.mul_comm] at h
  have hm := Nat.mod_lt (n+q-1) pos
  omega

theorem preserves {B U E : Nat} {s t : State}
    (step : Step B U E s t) (hs : Safe B U E s) :
    Safe B U E t ∧ t.spent + s.debt + s.earned ≤ s.spent + t.debt + t.earned := by
  cases step with
  | deny => exact ⟨hs, by omega⟩
  | age d => simp [Safe] at hs ⊢; omega
  | expire h => simp [Safe] at hs ⊢; omega
  | admit f r round =>
    have fits := valid hs f
    obtain ⟨a,b,c,h⟩ := hs
    simp only [Safe]
    by_cases low : B ≤ s.count + 1
    · rw [Nat.min_eq_left low]
      rcases round with z | pair <;> omega
    · rw [Nat.min_eq_right (by omega), Nat.add_mul, Nat.one_mul]
      rcases round with z | pair <;> omega

inductive Run (U E : Nat) : Nat → State → Nat → State → Prop
  | nil (B : Nat) (s : State) : Run U E B s B s
  | more {A B : Nat} {s t v : State} :
      Run U E A s B t → Step B U E t v → Run U E A s B v
  | reset {A B : Nat} {s t : State} (C : Nat) :
      Run U E A s B t → Run U E A s C ⟨C*U,C*U,C,t.spent,t.earned⟩

theorem conservation {A B U E : Nat} {s t : State}
    (trace : Run U E A s B t) (hs : Safe A U E s) :
    Safe B U E t ∧ t.spent + (B*U - t.debt) + s.earned ≤
      s.spent + (A*U - s.debt) + t.earned := by
  induction trace with
  | nil => exact ⟨hs, by omega⟩
  | more _ step ih =>
    obtain ⟨h, prior⟩ := ih hs
    obtain ⟨next, work⟩ := preserves step h
    have h1 := h.2.2.1
    have h2 := next.2.2.1
    exact ⟨next, by omega⟩
  | reset C _ ih =>
    obtain ⟨_, prior⟩ := ih hs
    simp only [Safe]
    omega

/-- Relative clock translations preserve live debt. -/
theorem translate (t now d : Nat) (le : d ≤ now) :
    (t - d) - (now - d) = t - now := by omega

/-- Exact split, without truncating a fingerprint. Valid after any bijection. -/
theorem quotientIdentity (x y groups : Nat)
    (slot : x % groups = y % groups) (tag : x / groups = y / groups) : x = y := by
  have h := Nat.mod_add_div x groups
  rw [slot, tag] at h
  exact h.symm.trans (Nat.mod_add_div y groups)

/-- Any old entry becomes replaceable after this much credit if it is
    not renewed. The same statement applies independently to every slot. -/
theorem drain {B U E G : Nat} {s : State} (hs : Safe B U E s)
    (elapsed rate : Nat) (positive : rate > 0)
    (wait : (B*U + E + G + rate - 1) / rate ≤ elapsed) :
    s.upper + G ≤ elapsed * rate := by
  have h := (roundedAnchor (B*U + E + G) rate positive).1
  have p := Nat.mul_le_mul_right rate wait
  have a := hs.2.1
  have b := hs.2.2.1
  omega

theorem timelyReturn (deadline now guard : Nat)
    (repaid : deadline ≤ now) (early : now < deadline + guard) :
    deadline - now = 0 ∧ ¬ deadline + guard ≤ now := by omega

/-- Injective charging for a fixed no-refill window of fresh identities.
    E k j is an eligible edge after excluding the initial unavailable slots.
    A single request is one identity. Slots do not become available mid-run. -/
inductive Greedy (E : Nat → Nat → Prop) : List Nat → List Nat → List Nat → Prop
  | nil : Greedy E [] [] []
  | take {seen keys slots : List Nat} (k j : Nat)
      (before : Greedy E seen keys slots) (edge : E k j) (free : j ∉ slots) :
      Greedy E (k::seen) (k::keys) (j::slots)
  | refuse {seen keys slots : List Nat} (k : Nat)
      (before : Greedy E seen keys slots) (full : ∀ j, E k j → j ∈ slots) :
      Greedy E (k::seen) keys slots

theorem maximal {E : Nat → Nat → Prop} {seen keys slots : List Nat}
    (g : Greedy E seen keys slots) :
    keys.length = slots.length ∧ slots.Nodup ∧
    ∀ k ∈ seen, ∀ j, E k j → k ∈ keys ∨ j ∈ slots := by
  induction g with
  | nil => simp
  | take k j _ _ free ih =>
    obtain ⟨len, nd, h⟩ := ih
    refine ⟨by simp [len], List.nodup_cons.mpr ⟨free,nd⟩, ?_⟩
    intro x hx y e
    rcases List.mem_cons.mp hx with rfl | old
    · simp
    · rcases h x old y e with a | a <;> simp [a]
  | refuse k _ full ih =>
    obtain ⟨len,nd,h⟩ := ih
    refine ⟨len,nd,?_⟩
    intro x hx y e
    rcases List.mem_cons.mp hx with rfl | old
    · exact Or.inr (full y e)
    · exact h x old y e

theorem card {xs ys : List Nat} (nd : xs.Nodup) (sub : ∀ x ∈ xs, x ∈ ys) :
    xs.length ≤ ys.length := by
  induction xs generalizing ys with
  | nil => simp
  | cons x xs ih =>
    obtain ⟨absent,tail⟩ := List.nodup_cons.mp nd
    have hx := sub x (by simp)
    have bound := ih (ys := ys.erase x) tail (by
      intro a ha
      have ne : a ≠ x := by intro eq; subst a; contradiction
      exact (List.mem_erase_of_ne ne).mpr (sub a (List.mem_cons_of_mem x ha)))
    rw [List.length_erase_of_mem hx] at bound
    have pos := List.length_pos_of_mem hx
    simp only [List.length_cons]
    omega

/-- Any feasible offline matching is at most twice as large. Partition
    its edges into matched keys and missed keys with distinct occupied slots. -/
theorem overload {E : Nat → Nat → Prop} {seen keys slots : List Nat}
    (g : Greedy E seen keys slots) (common missed : List Nat) (assign : Nat → Nat)
    (unique : common.Nodup) (injective : (missed.map assign).Nodup)
    (accepted : ∀ k ∈ common, k ∈ keys)
    (rejected : ∀ k ∈ missed, k ∈ seen ∧ k ∉ keys ∧ E k (assign k)) :
    common.length + missed.length ≤ 2 * keys.length := by
  obtain ⟨len,_,cover⟩ := maximal g
  have a := card unique accepted
  have b := card (ys := slots) injective (by
    intro j hj
    obtain ⟨k,hk,rfl⟩ := List.mem_map.mp hj
    obtain ⟨known,no,edge⟩ := rejected k hk
    exact (cover k known (assign k) edge).resolve_left no)
  rw [List.length_map] at b
  omega

theorem capacity {E : Nat → Nat → Prop} {seen keys slots : List Nat}
    (g : Greedy E seen keys slots) (available : List Nat)
    (belongs : ∀ j ∈ slots, j ∈ available) : keys.length ≤ available.length := by
  obtain ⟨len,nd,_⟩ := maximal g
  exact len ▸ card nd belongs

/-- Ongoing traffic after a surge. For a fresh eligible request let candidates
    be its distinct candidate slots. Every slot blocked by something other than
    old debt must be counted, including live reservations. If there is at least
    one more candidate than new blockers, a full scan finds space by the bound. -/
theorem rollingRecovery {B U E G rate elapsed : Nat} (positive : rate > 0)
    (wait : (B*U + E + G + rate - 1) / rate ≤ elapsed)
    (candidates blockers : List Nat) (old : Nat → State)
    (unique : candidates.Nodup) (room : blockers.length < candidates.length)
    (safe : ∀ i ∈ candidates, Safe B U E (old i)) :
    ∃ i ∈ candidates, i ∉ blockers ∧ (old i).upper + G ≤ elapsed * rate := by
  by_cases h : ∀ i ∈ candidates, i ∈ blockers
  · have bad := card unique h
    omega
  · apply Classical.byContradiction
    intro none
    apply h
    intro i member
    apply Classical.byContradiction
    intro absent
    exact none ⟨i,member,absent,drain (safe i member) elapsed rate positive wait⟩

/-- A saturated rounded clock cannot delay an otherwise legal next debit
    when the exact shadow has at least E units of slack. -/
theorem headroom {B U E : Nat} {s : State}
    (hs : Safe B U E s) (slack : s.debt + U + E ≤ B*U) : Fit B U s := by
  have e := hs.2.1
  exact Or.inl (by omega)

/-- In the burst-one static fast path, an integer wall-clock threshold
    yields exactly the same readiness test as full fixed-point arithmetic. -/
theorem wallEquivalent (unit rate elapsed : Nat) (positive : rate > 0) :
    (unit + rate - 1) / rate ≤ elapsed ↔ unit ≤ elapsed * rate := by
  constructor
  · intro h
    exact Nat.le_trans (roundedAnchor unit rate positive).1 (Nat.mul_le_mul_right rate h)
  · intro h
    apply Nat.le_of_lt_succ
    rw [Nat.div_lt_iff_lt_mul positive, Nat.succ_mul]
    omega

/-- Per-lane SWAR addition cannot carry into the next byte. For x = lane
    XOR query, both high bits are absent exactly when the lane matches. -/
theorem zeroByte (x : Nat) (byte : x < 256) :
    x % 128 + 127 < 256 ∧
    ((x < 128 ∧ x % 128 + 127 < 128) ↔ x = 0) := by omega

theorem splitTag (x y : Nat) :
    (x % 256 = y % 256 ∧ x / 256 = y / 256) ↔ x = y := by omega

private theorem orderedProduct {x y sets radix step : Nat}
    (sep : step ≤ sets) (pos : step > 0)
    (g : x * sets / radix = y * sets / radix)
    (t : x * sets % radix / step = y * sets % radix / step) :
    x ≤ y := by
  apply Classical.byContradiction
  intro h
  have le := Nat.mul_le_mul_right sets (show y + 1 ≤ x by omega)
  rw [Nat.add_mul, Nat.one_mul] at le
  have a := Nat.mod_add_div (x * sets) radix
  have b := Nat.mod_add_div (y * sets) radix
  have c := Nat.mod_add_div (x * sets % radix) step
  have d := Nat.mod_add_div (y * sets % radix) step
  have e := Nat.mod_lt (x * sets % radix) pos
  rw [g] at a
  rw [t] at c
  omega

/-- The radix is 2^(64-stripeBits). Removing low remainder bits
    discards no identity information if the quantization step ≤ sets. -/
theorem scaledIdentity (x y sets radix step : Nat)
    (sep : step ≤ sets) (pos : step > 0)
    (g : x * sets / radix = y * sets / radix)
    (t : x * sets % radix / step = y * sets % radix / step) :
    x = y := Nat.le_antisymm (orderedProduct sep pos g t) (orderedProduct sep pos g.symm t.symm)

/-- An ordered head that is still busy rules out its entire tail. -/
theorem busyHead {head now : Nat} {tail : List Nat}
    (ordered : ∀ d ∈ tail, head ≤ d) (busy : now < head) :
    ∀ d ∈ tail, now < d := by
  intro d hd
  exact Nat.lt_of_lt_of_le busy (ordered d hd)

/-- Replacement requires re-reading the candidate's actual deadline.
    This implication holds even if the candidate hint is stale. -/
theorem checkedReuse {B U E now grace : Nat} {s : State}
    (hs : Safe B U E s) (checked : s.upper + grace ≤ now) :
    s.debt - now = 0 := by
  have h := hs.1
  omega

/-- A cold exact miss after the floor is paid commits the same
    burst-one transition as the general admission path. -/
theorem coldInsert (unit spent earned : Nat) :
    Step 1 unit 0 ⟨0,0,0,spent,earned⟩ ⟨unit,unit,1,spent+unit,earned⟩ := by
  have h := Step.admit (B := 1) (U := unit) (E := 0)
    ⟨0,0,0,spent,earned⟩ (Or.inr (Nat.zero_lt_succ 0)) 0 (Or.inl rfl)
  simpa using h

/-- The directory is an exact multiplicity for physical overflow residents.
    A debt may have matured before the physical slot is reclaimed. -/
def Indexed (entries : List Nat) (refs : Nat → Nat) : Prop :=
  ∀ h, refs h = entries.count h

def acquire (refs : Nat → Nat) (home h : Nat) : Nat :=
  refs h + if home = h then 1 else 0

def release (refs : Nat → Nat) (home h : Nat) : Nat :=
  refs h - if home = h then 1 else 0

theorem routeEmpty : Indexed [] (fun _ => 0) := by
  intro h
  simp

theorem routeInsert {xs : List Nat} {r : Nat → Nat} (i : Indexed xs r) (a : Nat) :
    Indexed (a :: xs) (acquire r a) := by
  intro h
  simp [acquire, i h, List.count_cons]

/-- Removing a particular resident decrements exactly its own home.
    The other residents need not have distinct home indices. -/
theorem routeRemove {pre post : List Nat} {r : Nat → Nat} (a : Nat)
    (i : Indexed (pre ++ a :: post) r) :
    0 < r a ∧ Indexed (pre ++ post) (release r a) := by
  constructor
  · simp [i a, List.count_append, List.count_cons]
    omega
  · intro h
    simp only [release, i h, List.count_append, List.count_cons, beq_iff_eq]
    split <;> omega

theorem routeReplace {pre post : List Nat} {r : Nat → Nat} (a b : Nat)
    (i : Indexed (pre ++ a :: post) r) :
    Indexed (b :: (pre ++ post)) (acquire (release r a) b) :=
  routeInsert (routeRemove a i).2 b

theorem routeVisible {xs : List Nat} {r : Nat → Nat} (i : Indexed xs r) (h : Nat) :
    r h = 0 ↔ h ∉ xs := by
  rw [i h]
  rw [List.count_eq_zero]

/-- A live overflow record cannot be missed by a zero-count shortcut.
    Its abstract spend still passes the conservation guard. -/
theorem routeConservation {xs : List Nat} {r : Nat → Nat} (i : Indexed xs r)
    {h : Nat} (resident : h ∈ xs) {A B U E : Nat} {s t : State}
    (trace : Run U E A s B t) (safe : Safe A U E s) :
    r h ≠ 0 ∧ t.spent + (B*U - t.debt) + s.earned ≤
        s.spent + (A*U - s.debt) + t.earned := by
  exact ⟨fun z => (routeVisible i h).mp z resident, (conservation trace safe).2⟩

theorem routeCapacity {xs : List Nat} {r : Nat → Nat} (i : Indexed xs r)
    (bound : xs.length ≤ 33554432) (h : Nat) : r h < 67108864 := by
  have n : xs.count h ≤ xs.length := List.count_le_length
  rw [i h]
  omega

theorem routeWord (used refs : Nat) (w : used ≤ 32) (b : refs < 67108864) :
    let word := used * 67108864 + refs
    word < 4294967296 ∧ word / 67108864 = used ∧ word % 67108864 = refs := by
  dsimp
  omega

/-- Two addresses in the same group must be less than one suffix block
    apart. The suffix block width is 2^suffixBits. -/
private theorem suffixGap (x y m scale block : Nat) (_n : 0 < m)
    (s : 0 < scale) (b : 0 < block) (lim : scale ≤ m)
    (same : x*m/(scale*block) = y*m/(scale*block)) : x < y + block := by
  have p := Nat.mul_pos s b
  have ax := Nat.mod_add_div (x*m) (scale*block)
  have ay := Nat.mod_add_div (y*m) (scale*block)
  have ax' := Nat.mod_lt (x*m) p
  rw [same] at ax
  apply Classical.byContradiction
  intro bad
  have z := Nat.mul_le_mul_right m (show y+block ≤ x by omega)
  rw [Nat.add_mul, Nat.mul_comm block m] at z
  have v := Nat.mul_le_mul_right block lim
  omega

theorem suffixIdentity (x y m scale block : Nat) (_n : 0 < m)
    (s : 0 < scale) (b : 0 < block) (lim : scale ≤ m)
    (same : x*m/(scale*block) = y*m/(scale*block))
    (low : x%block = y%block) : x = y := by
  have a := suffixGap x y m scale block _n s b lim same
  have c := suffixGap y x m scale block _n s b lim same.symm
  have u := Nat.mod_add_div x block
  have v := Nat.mod_add_div y block
  rcases Nat.lt_trichotomy (x/block) (y/block) with lt | eq | gt
  · have k := Nat.mul_le_mul_left block (show x/block + 1 ≤ y/block by omega)
    rw [Nat.mul_add, Nat.mul_one] at k
    omega
  · rw [eq] at u
    omega
  · have k := Nat.mul_le_mul_left block (show y/block + 1 ≤ x/block by omega)
    rw [Nat.mul_add, Nat.mul_one] at k
    omega

/-- Restore starts with the block containing the lower boundary.
    The true address uses this block or the immediately following one. -/
theorem suffixBlocks {x m scale block : Nat} (n : 0 < m)
    (s : 0 < scale) (b : 0 < block) (lim : scale ≤ m) :
    let g := x*m/(scale*block)
    let q := g*scale/m
    q ≤ x/block ∧ x/block ≤ q+1 := by
  let g := x*m/(scale*block)
  let q := g*scale/m
  change q ≤ x/block ∧ x/block ≤ q+1
  have base : q*m ≤ g*scale := Nat.div_mul_le_self _ _
  have lower : g*(scale*block) ≤ x*m := Nat.div_mul_le_self _ _
  have upper : x*m < (g+1)*(scale*block) := (Nat.div_lt_iff_lt_mul (Nat.mul_pos s b)).mp (by exact Nat.lt_succ_self g)
  have top : g*scale < (q+1)*m := (Nat.div_lt_iff_lt_mul n).mp (by exact Nat.lt_succ_self q)
  constructor
  · apply (Nat.le_div_iff_mul_le b).mpr
    apply Nat.le_of_mul_le_mul_right _ n
    have z := Nat.mul_le_mul_right block base
    rw [Nat.mul_assoc q, Nat.mul_comm m block, ← Nat.mul_assoc q, Nat.mul_assoc g] at z
    exact Nat.le_trans z lower
  · apply Nat.le_of_lt_succ
    apply (Nat.div_lt_iff_lt_mul b).mpr
    apply Nat.lt_of_mul_lt_mul_right
    have z : (g+1)*scale ≤ (q+1+1)*m := by
      rw [Nat.add_mul g, Nat.add_mul (q+1), Nat.one_mul, Nat.one_mul]
      omega
    have v := Nat.mul_le_mul_right block z
    rw [Nat.mul_assoc (g+1), Nat.mul_assoc (q+1+1), Nat.mul_comm m block, ← Nat.mul_assoc (q+1+1)] at v
    exact Nat.lt_of_lt_of_le upper v

/-- The actual two-candidate decoder. A low guess lies in the previous
    group, so comparing the scaled index identifies which block to use. -/
theorem suffixRestore {x m scale block : Nat} (n : 0 < m)
    (s : 0 < scale) (b : 0 < block) (lim : scale ≤ m) :
    let g := x*m/(scale*block)
    let q := g*scale/m
    let a := q*block + x%block
    (if a*m/(scale*block) < g then a+block else a) = x := by
  let g := x*m/(scale*block)
  let q := g*scale/m
  let a := q*block + x%block
  change (if a*m/(scale*block) < g then a+block else a) = x
  have h : q ≤ x/block ∧ x/block ≤ q+1 := suffixBlocks n s b lim
  have e := Nat.mod_add_div x block
  rw [Nat.mul_comm block] at e
  have ha : a = q*block + x%block := rfl
  by_cases eq : x/block = q
  · rw [eq] at e
    have correct : a = x := by omega
    rw [correct]
    exact if_neg (Nat.lt_irrefl g)
  · rw [show x/block = q+1 by omega, Nat.add_mul, Nat.one_mul] at e
    have correct : a+block = x := by omega
    have le : a*m/(scale*block) ≤ g := by
      apply (Nat.le_div_iff_mul_le (Nat.mul_pos s b)).mpr
      exact Nat.le_trans (Nat.div_mul_le_self _ _) (Nat.mul_le_mul_right m (by omega))
    have lt : a*m/(scale*block) < g := by
      apply Nat.lt_of_le_of_ne le
      intro same
      have u := suffixGap x a m scale block n s b lim same.symm
      omega
    rw [if_pos lt, correct]

/-- Preserving a route while a sibling entry is removed under the same
    home is necessary even when the old slot itself is fully repaid. -/
theorem siblingStillVisible {r : Nat → Nat} {xs : List Nat} (h : Nat)
    (links : Indexed (h :: h :: xs) r) : release r h h ≠ 0 := by
  have kept : Indexed (h :: xs) (release r h) :=
    (routeRemove (pre := []) (post := h :: xs) h links).2
  exact fun z => (routeVisible kept h).mp z (by simp)

/-- After checking the grant floor and both primaries, any outstanding
    shadow debt must be covered by a physical overflow resident. If the
    directory is empty the fast path may then use a zero upper bound. -/
def RoutedFit (B U : Nat) (s : State) (refs : Nat → Nat) (h : Nat) : Prop :=
  (if refs h = 0 then 0 else s.upper) + U ≤ B*U ∨ s.count < B

/-- The guarded fast debit refines a full zero-rounding debit, including
    the case where lookup skipped six groups. The ledger's ordinary
    conservation theorem then extends to this next event. -/
theorem guardedDebit {xs : List Nat} {r : Nat → Nat} {h A B U E : Nat}
    {s t : State} (trace : Run U E A s B t) (safe : Safe A U E s)
    (index : Indexed xs r) (cover : t.upper > 0 → h ∈ xs)
    (check : RoutedFit B U t r h) :
    let v : State := ⟨t.debt+U,t.upper+U,min B (t.count+1),t.spent+U,t.earned⟩
    Run U E A s B v ∧ Safe B U E v ∧
      v.spent + (B*U-v.debt) + s.earned ≤ s.spent + (A*U-s.debt) + v.earned := by
  have get : (if r h = 0 then 0 else t.upper) = t.upper := by
    split
    next no =>
      have z := (routeVisible index h).mp no
      have empty : ¬ t.upper > 0 := fun pos => z (cover pos)
      omega
    next => rfl
  unfold RoutedFit at check
  rw [get] at check
  have nextRun := Run.more trace (Step.admit t check 0 (Or.inl rfl))
  exact ⟨nextRun, conservation nextRun safe⟩

/-- Selected fresh reservations occupy at most the available prefix
    capacity, even after alternatives are discarded. -/
theorem denseCommit (used held chosen limit : Nat)
    (fits : used+held ≤ limit) (select : chosen ≤ held) (width : limit ≤ 32) :
    used+chosen ≤ limit ∧ used+chosen ≤ 32 := by omega


/-- Bound the error from the ceiling of a fixed-point reciprocal.
    The caller chooses D=2^40, a=2^floor(log2 G), i<G<=2^20. -/
theorem reciprocalBlock (i a g D : Nat) (index : i < g)
    (bound : g*g ≤ D) (pos : 0 < D) :
    i * ((D*a+g-1)/g) / D = i*a/g := by
  have gpos : 0 < g := by omega
  let r := (D*a+g-1)/g
  let q := i*a/g
  obtain ⟨lo,hi⟩ := roundedAnchor (D*a) g gpos
  have rl : D*a ≤ r*g := lo
  have rh : r*g < D*a+g := hi
  have ql : q*g ≤ i*a := Nat.div_mul_le_self (i*a) g
  have qh : i*a+1 ≤ (q+1)*g := (Nat.div_lt_iff_lt_mul gpos).mp (Nat.lt_succ_self q)
  have l : q*D ≤ i*r := by
    apply Nat.le_of_mul_le_mul_right _ gpos
    calc
      q*D*g = q*g*D := by ac_rfl
      _ ≤ i*a*D := Nat.mul_le_mul_right D ql
      _ = i*(D*a) := by ac_rfl
      _ ≤ i*(r*g) := Nat.mul_le_mul_left i rl
      _ = i*r*g := by ac_rfl
  have h : i*r < (q+1)*D := by
    have ig : i*g < D := Nat.lt_of_lt_of_le (Nat.mul_lt_mul_of_pos_right index gpos) bound
    apply Nat.lt_of_mul_lt_mul_right (a := g)
    calc
      i*r*g = i*(r*g) := by ac_rfl
      _ ≤ i*(D*a+g) := Nat.mul_le_mul_left i (Nat.le_of_lt rh)
      _ = i*a*D+i*g := by rw [Nat.mul_add]; ac_rfl
      _ < i*a*D+D := Nat.add_lt_add_left ig _
      _ = (i*a+1)*D := by rw [Nat.add_mul, Nat.one_mul]
      _ ≤ (q+1)*g*D := Nat.mul_le_mul_right D qh
      _ = (q+1)*D*g := by ac_rfl
  exact Nat.le_antisymm (Nat.le_of_lt_succ ((Nat.div_lt_iff_lt_mul pos).mpr h))
    ((Nat.le_div_iff_mul_le pos).mpr l)

theorem productFits (i factor : Nat) (hi : i < 1048576) (hf : factor ≤ 1099511627776) :
    i*factor < 1152921504606846976 := by
  have h := Nat.mul_le_mul_left i hf
  omega

/-- Advancing a group origin to a grid point at or before the current
    instant changes neither remaining debt nor any future eligibility. -/
theorem localMove (v base base' now : Nat) (mono : base ≤ base') (past : base' ≤ now) :
    let updated := v - (base'-base)
    base'+updated-now = base+v-now ∧
    (base+v > now → base'+updated = base+v) ∧ updated ≤ v := by
  dsimp
  omega

theorem localFits (now cost grid mask : Nat) (positive : 0 < grid)
    (space : cost + grid - 1 ≤ mask) :
    let origin := now / grid * grid
    origin ≤ now ∧ now+cost-origin ≤ mask := by
  have h := Nat.mod_add_div now grid
  rw [Nat.mul_comm grid] at h
  have rem := Nat.mod_lt now positive
  dsimp
  omega

theorem clockShift (deadline now delta : Nat) (before : delta ≤ now) :
    (deadline-delta)-(now-delta) = deadline-now := by omega

theorem descriptorFields (base hint word : Nat)
    (b : base < 8388608) (h : hint < 256) (w : word < 4294967296) :
    let encoded := base*1099511627776 + hint*4294967296 + word
    encoded < 9223372036854775808 ∧ encoded / 1099511627776 = base ∧
    encoded / 4294967296 % 256 = hint ∧ encoded % 4294967296 = word := by
  dsimp
  omega

theorem disjointPayload (i keyBits timeBits : Nat) :
    let p := i*(keyBits+timeBits)
    p+keyBits+timeBits = (i+1)*(keyBits+timeBits) := by
  rw [Nat.add_mul, Nat.one_mul]
  simp [Nat.add_assoc]

/-- With the header synchronized to the actual oldest deadline, changing
    the descriptor's origin cannot turn an outstanding debt into a victim. -/
theorem cachedVictim (cache v base base' now : Nat)
    (sync : cache = base+v) (ready : cache ≤ now)
    (mono : base ≤ base') (past : base' ≤ now) :
    base'+(v-(base'-base))-now = 0 ∧ base+v-now = 0 := by
  have move := (localMove v base base' now mono past).1
  omega

/-- A successful checked lookup appends a legal burst-one debit even
    after the relative timestamp has been recoded. -/
theorem localConservation {A U : Nat} {s t : State} (trace : Run U 0 A s 1 t)
    (safe : Safe A U 0 s) (v base base' now : Nat)
    (physical : t.upper = base+v-now) (mono : base ≤ base') (past : base' ≤ now)
    (ready : base'+(v-(base'-base)) ≤ now) :
    let next : State := ⟨t.debt+U,t.upper+U,min 1 (t.count+1),t.spent+U,t.earned⟩
    Run U 0 A s 1 next ∧ Safe 1 U 0 next ∧
      next.spent + (U-next.debt) + s.earned ≤ s.spent + (A*U-s.debt) + next.earned := by
  have move := (localMove v base base' now mono past).1
  have fit : Fit 1 U t := Or.inl (by rw [Nat.one_mul]; omega)
  have run := Run.more trace (Step.admit t fit 0 (Or.inl rfl))
  have result := conservation run safe
  rw [Nat.one_mul] at result
  exact ⟨run,result⟩

/-- The actual rounded-up factor fits the bound used by productFits. -/
theorem reciprocalBound (a g D : Nat) (positive : g > 0) (size : a ≤ g) :
    (D*a+g-1)/g ≤ D := by
  have m := Nat.mul_le_mul_left D size
  apply Nat.le_of_lt_succ
  rw [Nat.div_lt_iff_lt_mul positive, Nat.succ_mul]
  omega

/-- Appending behind the remaining residents preserves the ordered
    queue, even if a base advance clamps old, repaid entries. -/
theorem orderedAppend (xs : List Nat) (due base : Nat)
    (sorted : xs.Pairwise (· ≤ ·)) (last : ∀ x ∈ xs, x ≤ due)
    (bound : base ≤ due) :
    (xs.map (fun d => max base d) ++ [due]).Pairwise (· ≤ ·) := by
  induction xs with
  | nil => simp
  | cons a rest ih =>
    obtain ⟨first,tail⟩ := List.pairwise_cons.mp sorted
    have upper : ∀ x ∈ rest, x ≤ due := fun x hx => last x (List.mem_cons_of_mem _ hx)
    simp only [List.map_cons, List.cons_append, List.pairwise_cons]
    constructor
    · intro d hd
      rcases List.mem_append.mp hd with h | h
      · obtain ⟨x,hx,rfl⟩ := List.mem_map.mp h
        have f := first x hx
        omega
      · have f := last a (by simp)
        simp at h
        omega
    · exact ih tail upper

/-- A full ordered queue has a successor. Publishing its exact time
    is a lawful head cache after removing the repaid victim. -/
theorem rotateCache (head successor base now due : Nat) (tail : List Nat)
    (ready : head ≤ now) (origin : base ≤ now) (future : now ≤ due)
    (sorted : (head::successor::tail).Pairwise (· ≤ ·))
    (bounded : ∀ x ∈ successor::tail, x ≤ due) :
    let next := (successor::tail).map (fun d => max base d) ++ [due]
    head-now = 0 ∧ next.head? = some (max base successor) ∧
    (max base successor)-now = successor-now ∧ next.Pairwise (· ≤ ·) := by
  refine ⟨by omega, rfl, by omega, ?_⟩
  exact orderedAppend _ due base (List.pairwise_cons.mp sorted).2 bounded (by omega)

theorem boundedClock (clock elapsed cost : Nat) (before : clock < 4000000000000000000)
    (limit : cost ≤ 1000000000000000000) :
    let advanced := clock + min elapsed (2*cost)
    advanced + cost < 9223372036854775808 ∧
    (advanced ≥ 4000000000000000000 → advanced%1099511627776 < 1099511627776) := by
  dsimp
  omega


/-- One cyclic shift stays inside its region and is undone by the inverse
    shift. The same argument covers the merged tail of 17..31 groups. -/
def spin (x width delta : Nat) :=
  if x+delta < width then x+delta else x+delta-width

def unspin (y width delta : Nat) :=
  if y < delta then y+width-delta else y-delta

theorem regionInverse (x width delta : Nat) (inside : x < width)
    (positive : 0 < delta) (short : delta < width) :
    spin x width delta < width ∧ spin x width delta ≠ x ∧
    unspin (spin x width delta) width delta = x := by
  unfold spin unspin
  split <;> split <;> omega

/-- Even if a destination is reached by both primaries, a stored choice
    fixes the permutation and hence identifies the correct source. -/
theorem regionalTag (x y m scale block : Nat) (n : 0 < m) (s : 0 < scale)
    (b : 0 < block) (lim : scale ≤ m)
    (dest inv : Nat → Nat) (left : ∀ i, inv (dest i) = i)
    (same : dest (x*m/(scale*block)) = dest (y*m/(scale*block)))
    (low : x%block = y%block) : x = y := by
  have eq := congrArg inv same
  rw [left,left] at eq
  exact suffixIdentity x y m scale block n s b lim eq low

theorem pairDigits (a b : Nat) (ea : a ≤ 32) (eb : b ≤ 32) :
    let p := a+33*b
    p < 2048 ∧ p%33 = a ∧ p/33 = b := by dsimp; omega

theorem pairEdit (a b : Nat) (ea : a < 32) (eb : b < 32) :
    let p := a+33*b
    (p+1)%33 = a+1 ∧ (p+1)/33 = b ∧
    (p+33)%33 = a ∧ (p+33)/33 = b+1 ∧
    (p+1)-1 = p ∧ (p+33)-33 = p := by dsimp; omega

theorem routeDescriptor (a b c state epoch : Nat) (ha : a < 2048)
    (hb : b < 2048) (hc : c < 2048) (hs : state ≤ 96) (he : epoch < 8388608) :
    let w := a + 2048*b + 4194304*c + 8589934592*state + 1099511627776*epoch
    w < 9223372036854775808 ∧ w%2048 = a ∧ w/2048%2048 = b ∧
    w/4194304%2048 = c ∧ w/8589934592%128 = state ∧ w/1099511627776 = epoch := by
  dsimp
  omega

theorem prefixHead (n h : Nat) (size : n ≤ 32)
    (legal : h = 64 ∨ h = 0 ∨ (n = 32 ∧ h < 32)) :
    let s := n+h
    s ≤ 96 ∧ (if s/32%2 = 1 then 32 else s%32) = n ∧
    (if s ≥ 64 then 64 else if s ≥ 32 then s%32 else 0) = h := by
  dsimp
  split <;> split <;> first | omega | split <;> omega

theorem routeId (source choice other alt : Nat)
    (hc : choice < 8) (ha : alt < 8) :
    8*source+choice = 8*other+alt ↔ source = other ∧ choice = alt := by omega

/-- One choice from one source maps to one group. The projection of
    such residents to distinct physical positions fits in a 32-slot group. -/
theorem physicalDigit (positions : List Nat) (distinct : positions.Nodup)
    (bound : ∀ i ∈ positions, i < 32) : positions.length ≤ 32 := by
  have sub : positions ⊆ List.range 32 := fun i h => List.mem_range.mpr (bound i h)
  simpa using card (ys := List.range 32) distinct (fun _ h => sub h)

theorem perChoiceVisible {xs : List Nat} {r : Nat → Nat} (idx : Indexed xs r)
    (source choice : Nat) (hit : 8*source+choice ∈ xs) :
    r (8*source+choice) > 0 := by
  exact Nat.pos_of_ne_zero (fun z => (routeVisible idx _).mp z hit)

/-- Warm observations are deliberately arbitrary, including torn scheduling
    across different producers. They cannot update or authorize a debit. -/
inductive Stream (B U E : Nat) : State → State → Prop
  | start (s : State) : Stream B U E s s
  | hint {s t : State} (observed : Nat) : Stream B U E s t → Stream B U E s t
  | scalar {s t v : State} : Stream B U E s t → Step B U E t v → Stream B U E s v

theorem windowRefinement {B U E : Nat} {s t : State} (stream : Stream B U E s t) :
    Run U E B s B t := by
  induction stream with
  | start => exact Run.nil _ _
  | hint _ _ ih => exact ih
  | scalar _ step ih => exact Run.more ih step

theorem windowConservation {B U E : Nat} {s t : State} (stream : Stream B U E s t)
    (safe : Safe B U E s) :
    Safe B U E t ∧ t.spent + (B*U-t.debt) + s.earned ≤
      s.spent + (B*U-s.debt) + t.earned :=
  conservation (windowRefinement stream) safe

/-- Fixed partitioning. A worker can mutate only a key routed to it.
    Backpressure, failed ownership checks, enqueue and response delivery
    cannot change the credit book. -/
abbrev Book := Nat → State

inductive Owned (owners U : Nat) : Book → Book → Prop
  | start (a) : Owned owners U a a
  | observe {a b} (worker : Nat) : Owned owners U a b → Owned owners U a b
  | applyKey {a b k worker v} : Owned owners U a b →
      worker = (k % 64) % owners → Step 1 U 0 (b k) v →
      Owned owners U a (fun j => if j = k then v else b j)

theorem sameOwner (k n : Nat) (size : n ∣ 64) : (k % 64) % n = k % n :=
  Nat.mod_mod_of_dvd k size

theorem ownerIsolation {k j n : Nat} (diff : k % n ≠ j % n) (size : n ∣ 64) :
    k % 64 ≠ j % 64 := by
  intro h
  apply diff
  rw [← sameOwner k n size, ← sameOwner j n size, h]

theorem projection {n U : Nat} {a b : Book} (tr : Owned n U a b) (key : Nat) :
    Run U 0 1 (a key) 1 (b key) := by
  induction tr with
  | start => exact Run.nil _ _
  | observe _ _ ih => exact ih
  | @applyKey b k worker v _ _ debit ih =>
    by_cases h : key = k
    · subst key
      simpa using Run.more ih debit
    · simpa [h] using ih

theorem ownedConservation {n U : Nat} {a b : Book} (tr : Owned n U a b)
    (initial : ∀ k, Safe 1 U 0 (a k)) (key : Nat) :
    Safe 1 U 0 (b key) ∧ (b key).spent + (1*U - (b key).debt) + (a key).earned ≤
      (a key).spent + (1*U - (a key).debt) + (b key).earned :=
  conservation (projection tr key) (initial key)

/-- Fingerprint, side nibble and residual identify the suffix and choice. -/
theorem lineTag (a b c d : Nat)
    (fp : a % 256 = b % 256) (side : 2*c + a/256%2 = 2*d + b/256%2)
    (high : a/512 = b/512) : a = b ∧ c = d := by omega

theorem lineFields (i c bit : Nat) (pos : i < 32) (alt : c < 8) (single : bit < 2) :
    2*c + bit < 16 ∧ 48 + i/2 < 64 ∧ i/8 < 4 ∧ (i%16)*4 + 4 ≤ 64 := by omega

theorem lineDisjoint (g h i j : Nat) (order : g < h) (left : i < 64) :
    64*g + i < 64*h + j := by omega

theorem lineStorage (key time : Nat) (enough : key ≥ 4) :
    64*8 + 32*(key-4+time) = 48*8 + 32*(key+time) := by omega

theorem clockClamp (last t : Nat) : last + (t-last) = max last t := by omega

/-- Solo producer and solo server. Abstract state 2 is a completed
    refusal, state 3 a completed grant. The Java DONE state combines
    this distinction with its published result. Count grants, not polls. -/
inductive Flight : Nat → Nat → Nat → Prop
  | empty : Flight 0 0 0
  | post {m d} : Flight 0 m d → Flight 1 m d
  | block {m d} : Flight 1 m d → Flight 2 m d
  | commit {m d} : Flight 1 m d → Flight 3 (m+1) d
  | refused {m d} : Flight 2 m d → Flight 0 m d
  | granted {m d} : Flight 3 m d → Flight 0 m (d+1)
  | stutter {p m d} : Flight p m d → Flight p m d

theorem mailboxBalance {p m d : Nat} (run : Flight p m d) :
    m = d + (if p = 3 then 1 else 0) := by
  induction run <;> simp_all

theorem deliveredBound {p m d n U : Nat} {a b : Book}
    (run : Flight p m d) (tr : Owned n U a b) (initial : ∀ k, Safe 1 U 0 (a k))
    (key : Nat) (accounted : m*U ≤ (b key).spent) :
    d*U + (1*U - (b key).debt) + (a key).earned ≤
      (a key).spent + (1*U - (a key).debt) + (b key).earned := by
  have h := mailboxBalance run
  have mono := Nat.mul_le_mul_right U (show d ≤ m by omega)
  have bound := (ownedConservation tr initial key).2
  omega

/-- One home and one low-five-bit bucket, projected over physical
    residents. Expiration alone does not remove a reference. -/
inductive Bucket : Nat → Nat → Prop
  | empty : Bucket 0 0
  | add {n c} : Bucket n c → Bucket (n+1) (min 3 (c+1))
  | remove {n c} : Bucket (n+1) c →
      Bucket n (if c = 3 then min 3 n else c-1)
  | retain {n c} : Bucket n c → Bucket n c

theorem bucketExact {n c} (tr : Bucket n c) : c = min 3 n := by
  induction tr with
  | empty => rfl
  | add _ ih => omega
  | remove _ ih => split <;> omega
  | retain _ ih => exact ih

theorem primaryNegative {n c} (tr : Bucket n c) (home spill : Prop)
    (resident : spill → n > 0) (miss : ¬ home) (clear : c = 0) :
    ¬ (home ∨ spill) := by
  have eq := bucketExact tr
  rintro (h|s)
  · exact miss h
  · have := resident s
    omega

/-- For a fixed suffix bucket and choice, a comparison at the
    destination sees precisely the residents of that source. -/
theorem recountInverse (src dest width delta : Nat)
    (hs : src < width) (hd : dest < width)
    (hp : 0 < delta) (hm : delta < width) :
    unspin dest width delta = src ↔ dest = spin src width delta := by
  constructor
  · unfold unspin spin
    split <;> split <;> omega
  · rintro rfl
    exact (regionInverse src width delta hs hp hm).2.2

theorem choiceFields (tag other c d : Nat)
    (lo : tag%256 = other%256) (side : tag/256%2 = other/256%2)
    (hi : tag/512 = other/512) (choice : c = d) :
    tag = other ∧ tag%32 = other%32 ∧ c = d := by omega

/-- Visible deadlines from two slots. Replacing a repaid destination
    and moving the source there changes only the newly charged key. -/
def remaining (q k due now : Nat) := if q = k then due-now else 0

theorem displacedDebt (q old victim fresh d e next now : Nat)
    (clear : e ≤ now) (diff : old ≠ fresh) :
    max (remaining q fresh next now) (remaining q old d now) =
      if q = fresh then next-now else
        max (remaining q old d now) (remaining q victim e now) := by
  unfold remaining
  have zero : e-now = 0 := by omega
  by_cases h : q = fresh
  · subst q
    simp [Ne.symm diff]
  · simp [h,zero]

/-- Outstanding queue distance is unchanged by unsigned wrapping. -/
theorem cursorDistance (start used : Nat) (cap : used ≤ 1073741824) :
    ((start+used)%18446744073709551616 + 18446744073709551616 -
      start%18446744073709551616)%18446744073709551616 = used := by omega

/-- Per-key callback projection. A credit is spent before an application
    execution. Dropping a callback or throwing cannot restore credit. -/
inductive Delivery (U : Nat) : State → State → Nat → Nat → Prop
  | start (s) : Delivery U s s 0 0
  | queue {s t pending sent} : Delivery U s t pending sent → Delivery U s t pending sent
  | step {s t v pending sent} : Delivery U s t pending sent → Step 1 U 0 t v →
      Delivery U s v pending sent
  | debit {s t v pending sent} : Delivery U s t pending sent → Step 1 U 0 t v →
      v.spent = t.spent + U → Delivery U s v (pending+1) sent
  | execute {s t pending sent} : Delivery U s t (pending+1) sent →
      Delivery U s t pending (sent+1)
  | abandon {s t pending sent} : Delivery U s t (pending+1) sent →
      Delivery U s t pending sent

theorem executionCredits {s t : State} {p d U : Nat} (tr : Delivery U s t p d) :
    Run U 0 1 s 1 t ∧ s.spent + (p+d)*U ≤ t.spent := by
  induction tr with
  | start => exact ⟨Run.nil _ _,by simp⟩
  | queue _ ih => exact ih
  | step _ charge ih =>
    refine ⟨Run.more ih.1 charge, ?_⟩
    obtain ⟨_,h⟩ := ih
    cases charge <;> first | exact h | exact Nat.le_trans h (Nat.le_add_right _ _)
  | debit _ charge paid ih =>
    refine ⟨Run.more ih.1 charge, ?_⟩
    obtain ⟨_,h⟩ := ih
    simp only [Nat.add_mul, Nat.one_mul] at h ⊢
    omega
  | execute _ ih =>
    simp only [Nat.add_mul, Nat.one_mul] at ih ⊢
    exact ⟨ih.1,by have := ih.2; omega⟩
  | abandon _ ih =>
    simp only [Nat.add_mul, Nat.one_mul] at ih ⊢
    exact ⟨ih.1,by have := ih.2; omega⟩

theorem dispatchConservation {s t : State} {p d U : Nat} (tr : Delivery U s t p d)
    (safe : Safe 1 U 0 s) :
    Safe 1 U 0 t ∧ (p+d)*U + (1*U-t.debt) + s.earned ≤
      (1*U-s.debt) + t.earned := by
  obtain ⟨run, credits⟩ := executionCredits tr
  obtain ⟨hs, bound⟩ := conservation run safe
  exact ⟨hs,by omega⟩

/-- A row consists of the tag (including placement) and absolute deadline.
    Moving the insertion hole past any prefix is a permutation of full rows. -/
abbrev Resident := Nat × Nat

theorem shiftPermutation (left right : List Resident) (r : Resident) :
    (left ++ r::right).Perm (r::(left ++ right)) := by
  induction left with
  | nil => exact List.Perm.refl _
  | cons x xs ih =>
    exact (List.Perm.cons x ih).trans (List.Perm.swap _ _ _)

theorem shiftPreserves (a b c d : List Resident) (r : Resident)
    (same : a ++ b = c ++ d) :
    (a ++ r::b).Perm (c ++ r::d) := by
  have old := shiftPermutation a b r
  rw [same] at old
  exact old.trans (shiftPermutation c d r).symm

/-- After the hole stops, all earlier deadlines are at most the new
    deadline and all later ones are at least it. -/
theorem sortedHole (left right : List Nat) (d : Nat)
    (before : (left ++ right).Pairwise (· ≤ ·))
    (low : ∀ a ∈ left, a ≤ d) (high : ∀ a ∈ right, d ≤ a) :
    (left ++ d::right).Pairwise (· ≤ ·) := by
  induction left with
  | nil => exact List.pairwise_cons.mpr ⟨high,before⟩
  | cons x xs ih =>
    obtain ⟨all,tail⟩ := List.pairwise_cons.mp before
    apply List.pairwise_cons.mpr
    refine ⟨?_,ih tail (fun a ha => low a (List.mem_cons_of_mem _ ha))⟩
    intro y hy
    rcases List.mem_append.mp hy with h | h
    · exact all y (List.mem_append.mpr (Or.inl h))
    · rcases List.mem_cons.mp h with rfl | z
      · exact low _ (by simp)
      · exact all y (List.mem_append.mpr (Or.inr z))

theorem ringIndex (head i n : Nat) (inside : head < 32) (rank : i < n)
    (length : n ≤ 32) (sparse : n < 32 → head = 0) :
    (head+i)%32 < n ∧ ((head+i)%32 + 32-head)%32 = i := by omega

/-- Both ordinary and reserve rows are indexed in one disjoint
    physical space. The semantic ledger is an independent deadline
    per identity. Stale physical rows need not match stale deadlines. -/
abbrev Slots := Nat → Resident
def Repays (s : Slots) (d : Nat → Nat) (now : Nat) : Prop :=
  ∀ k due, now < due → (d k = due ↔ ∃ i, s i = (k,due))

def place (s : Slots) (i k t : Nat) : Slots := fun j => if j = i then (k,t) else s j
def updateDue (d : Nat → Nat) (k t : Nat) := fun x => if x = k then t else d x

theorem stationary (s : Slots) (i k t j : Nat) (other : j ≠ i) :
    place s i k t j = s j := by simp [place, other]

theorem exactPlacement {s : Slots} {d : Nat → Nat} {now : Nat}
    (h : Repays s d now) (k i period : Nat)
    (paid : d k ≤ now) (free : (s i).2 ≤ now) :
    Repays (place s i k (now+period)) (updateDue d k (now+period)) now := by
  intro x t active
  constructor
  · intro eq
    by_cases same : x = k
    · subst x
      simp [updateDue] at eq
      exact ⟨i, by simp [place,eq]⟩
    · simp [updateDue,same] at eq
      obtain ⟨j, hj⟩ := (h x t active).mp eq
      have other : j ≠ i := by
        intro he
        subst j
        rw [hj] at free
        exact Nat.not_le_of_gt active free
      exact ⟨j, (stationary _ _ _ _ _ other).trans hj⟩
  · rintro ⟨j,hj⟩
    by_cases atSlot : j = i
    · subst j
      simp [place] at hj
      obtain ⟨rfl,rfl⟩ := hj
      simp [updateDue]
    · rw [stationary _ _ _ _ _ atSlot] at hj
      have eq := (h x t active).mpr ⟨j,hj⟩
      have diff : x ≠ k := by
        intro e
        subst x
        omega
      simp [updateDue,diff,eq]

theorem exactAdvance {s : Slots} {d : Nat → Nat} {now later : Nat}
    (h : Repays s d now) (elapsed : now ≤ later) : Repays s d later :=
  fun k t active => h k t (by omega)

theorem exactRebase {s : Slots} {d : Nat → Nat} {now delta : Nat}
    (h : Repays s d now) (bound : delta ≤ now) :
    Repays (fun i => ((s i).1,(s i).2-delta)) (fun k => d k-delta) (now-delta) := by
  intro k t active
  change d k - delta = t ↔ ∃ i, ((s i).1,(s i).2-delta) = (k,t)
  have future : now < t+delta := by omega
  constructor
  · intro eq
    obtain ⟨i,hi⟩ := (h k _ future).mp (by omega)
    exact ⟨i,by simp [hi]⟩
  · rintro ⟨i,hi⟩
    simp only [Prod.mk.injEq] at hi
    have e : s i = (k,t+delta) := by
      apply Prod.ext
      · exact hi.1
      · change (s i).2 = t+delta
        have := hi.2
        omega
    have := (h k _ future).mpr ⟨i,e⟩
    omega

/-- Admissibility follows from a complete miss over both tiers.
    Rejection when the eligible set is empty is a stuttering step. -/
theorem missIsPaid {s : Slots} {d : Nat → Nat} {now k : Nat}
    (h : Repays s d now) (ordinary reserve : Nat → Prop)
    (cover : ∀ i, ordinary i ∨ reserve i)
    (absent : ∀ i, ordinary i → (s i).1 = k → (s i).2 ≤ now)
    (absentReserve : ∀ i, reserve i → (s i).1 = k → (s i).2 ≤ now) : d k ≤ now := by
  by_cases a : now < d k
  · obtain ⟨i,hi⟩ := (h k _ a).mp rfl
    have eq : (s i).1 = k := by simp [hi]
    have ok : (s i).2 ≤ now := (cover i).elim
      (fun o => absent i o eq) (fun r => absentReserve i r eq)
    rw [hi] at ok
    exact ok
  · omega

theorem reserveGeometry (home g slot : Nat) (valid : home < g) (small : slot < 16) :
    home/4 < (g+3)/4 ∧ home/4/128 = home/512 ∧
      (home/512)*32+2*slot+1 < ((g+511)/512)*32 := by omega

theorem reserveByte (positions : List Nat) (distinct : positions.Nodup)
    (bound : ∀ i ∈ positions, i < 16) : positions.length ≤ 16 ∧ positions.length < 128 := by
  have lim := card (ys := List.range 16) distinct
    (fun i h => List.mem_range.mpr (bound i h))
  simp at lim
  omega

/-- An arbitrarily stale header or payload read cannot call execute.
    Only an ordered scalar step can issue callback credit. -/
inductive Prefetched (U : Nat) : State → State → Nat → Nat → Prop
  | start (s) : Prefetched U s s 0 0
  | read {s t p e} (stale : Nat) : Prefetched U s t p e → Prefetched U s t p e
  | skip {s t v p e} : Prefetched U s t p e → Step 1 U 0 t v → Prefetched U s v p e
  | grant {s t v p e} : Prefetched U s t p e → Step 1 U 0 t v → v.spent = t.spent+U →
      Prefetched U s v (p+1) e
  | callback {s t p e} : Prefetched U s t (p+1) e → Prefetched U s t p (e+1)
  | abort {s t p e} : Prefetched U s t (p+1) e → Prefetched U s t p e

theorem eraseReads {U p e : Nat} {s t : State} (tr : Prefetched U s t p e) :
    Delivery U s t p e := by
  induction tr with
  | start => exact .start _
  | read _ _ ih => exact ih
  | skip _ step ih => exact .step ih step
  | grant _ step paid ih => exact .debit ih step paid
  | callback _ ih => exact .execute ih
  | abort _ ih => exact .abandon ih

theorem prefetchedConservation {U p e : Nat} {s t : State}
    (tr : Prefetched U s t p e) (safe : Safe 1 U 0 s) :
    Safe 1 U 0 t ∧ (p+e)*U + (1*U-t.debt) + s.earned ≤ (1*U-s.debt) + t.earned :=
  dispatchConservation (eraseReads tr) safe


/-- Decode relative to a group origin. All coordinates are absolute except
    the stored residue. The origin is never later than a represented row. -/
def liftDue (m b raw : Nat) := b + (raw + (m - b%m)) % m

theorem residueExact (m b d : Nat) (lo : b ≤ d) (hi : d < b+m) :
    liftDue m b (d%m) = d := by
  have pos : 0 < m := by omega
  have small := Nat.mod_lt b pos
  have eq : (d+(m-b%m))%m = ((d-b)+m)%m := by
    have e : d+(m-b%m) = (d-b)+(b+(m-b%m)) := by omega
    rw [e, Nat.add_mod, ← Nat.mod_add_mod b, Nat.add_sub_of_le (Nat.le_of_lt small)]
    rw [← Nat.add_mod]
  unfold liftDue
  rw [Nat.mod_add_mod, eq, Nat.add_mod_right, Nat.mod_eq_of_lt (show d-b < m by omega)]
  omega

/-- A certified FIFO minimum and an upper bound on the newest deadline
    suffice to slide without reading or rewriting any other row. -/
theorem fifoSlide (m b d oldest newest : Nat)
    (ordered : oldest ≤ d) (latest : d ≤ newest)
    (floor : b ≤ oldest) (fits : newest < b+m) :
    liftDue m b (d%m) = d :=
  residueExact m b d (by omega) (by omega)

/-- Sweeping to a later base coalesces only fully paid deadlines. -/
theorem sweepDue (m b d now : Nat) (pos : 0 < m) (paid : b ≤ now) (fits : d < b+m) :
    liftDue m b ((max b d)%m) - now = d - now := by
  rw [residueExact m b _ (by omega) (by omega)]
  omega

theorem sweepRepays {s : Slots} {d : Nat → Nat} {now b : Nat}
    (h : Repays s d now) (paid : b ≤ now) :
    Repays (fun i => ((s i).1, max b (s i).2)) d now := by
  intro k t future
  change d k = t ↔ ∃ i, ((s i).1, max b (s i).2) = (k,t)
  rw [h k t future]
  apply exists_congr
  intro i
  rw [Prod.ext_iff, Prod.ext_iff]
  simp only
  omega

theorem markRetire (rows : List Nat) (home x : Nat)
    (other : home ≠ x) : (x ∈ home :: rows ↔ x ∈ rows) := by
  simp [Ne.symm other]

theorem markReplace (pre post : List Nat) (home old fresh : Nat) :
    home ∈ pre ++ fresh :: post ↔
    (home = fresh ∨ (if home = old then home ∈ pre ++ post
                      else home ∈ pre ++ old :: post)) := by
  by_cases same : home = old <;> simp [same, or_comm, or_left_comm, or_assoc]

theorem descriptorStable (s : Nat → Nat) (dest source value : Nat)
    (apart : dest ≠ source) :
    (fun i => if i = source then value else s i) dest = s dest := by simp [apart]

/-- Replacing time storage by a lossless lift does not change the ledger
    representation used by the placement and conservation lemmas. -/
theorem encodedRepays {s : Slots} {d : Nat → Nat} {now m : Nat}
    (b : Nat → Nat) (h : Repays s d now)
    (window : ∀ i, b i ≤ (s i).2 ∧ (s i).2 < b i+m) :
    Repays (fun i => ((s i).1, liftDue m (b i) ((s i).2 % m))) d now := by
  have eq : (fun i => ((s i).1, liftDue m (b i) ((s i).2 % m))) = s := by
    funext i
    rw [residueExact m (b i) _ (window i).1 (window i).2]
  rw [eq]
  exact h

/-- The provisional read touches the first word of an existing packed slot.
    The array was sized with ceil(slots * stride / 64) words. Its Java allocation
    checked the array length before the narrower cast of the word index. -/
theorem candidateRead (i slots stride : Nat) (validSlot : i < slots)
    (positive : 0 < stride) (allocated : (slots * stride + 63) / 64 < 2147483648) :
    i * stride / 64 < (slots * stride + 63) / 64 ∧
    i * stride / 64 < 2147483648 ∧ i * stride < 9223372036854775808 := by
  have h := Nat.mul_lt_mul_of_pos_right validSlot positive
  omega

/-- A sweep requires the old time window to be too small. Once the new
    deadline fits, an unchanged base excludes that case. If this owner
    writes no packed data between selection and a non-sliding commit,
    the selected first word is still current. Renewals and all other
    commits take the current word, even when a slide needed no sweep. -/
theorem firstWordCurrent (oldBase newBase mask due cached current : Nat)
    (fresh : Prop) [Decidable fresh] (fits : due ≤ newBase + mask)
    (serial : fresh → due ≤ oldBase + mask → current = cached) :
    (if fresh ∧ newBase = oldBase then cached else current) = current := by
  split
  · next h => exact (serial h.1 (by omega)).symm
  · rfl

/-- The 32-bit cache holds the upper part of a 47-bit residue.
    The 2^40-aligned origin is also aligned to a cache bucket. -/
theorem headFloorExact (b t : Nat) (grid : b % 1099511627776 = 0)
    (lo : b ≤ t) (hi : t < b + 140737488355328) :
    liftDue 140737488355328 b (t % 140737488355328 / 32768 * 32768) =
      t / 32768 * 32768 := by
  have e : t % 140737488355328 / 32768 * 32768 =
      t / 32768 * 32768 % 140737488355328 := by omega
  rw [e]
  apply residueExact <;> omega

theorem headSlide (t : Nat) :
    t / 32768 * 32768 / 1099511627776 = t / 1099511627776 := by omega

/-- Exact reads are required for an expiry or a victim tie in the same bucket. -/
def refineHead (t other : Nat) :=
  if t / 32768 = other / 32768 then t else t / 32768 * 32768

theorem headReady (t now : Nat) : refineHead t now ≤ now ↔ t ≤ now := by
  unfold refineHead
  split <;> omega

theorem headRanking (x y : Nat) :
    refineHead x y < refineHead y x ↔ x < y := by
  unfold refineHead
  split <;> split <;> omega

theorem wordPlacement {s : Slots} {d : Nat → Nat} {now : Nat}
    (h : Repays s d now) (k i period : Nat)
    (paid : d k ≤ now) (ready : refineHead (s i).2 now ≤ now) :
    Repays (place s i k (now+period)) (updateDue d k (now+period)) now :=
  exactPlacement h k i period paid ((headReady _ _).mp ready)

/-- The physical successor stays inside its 32-slot group even at wrap. -/
def fifoNext (i : Nat) := i / 32 * 32 + (i + 1) % 32

theorem fifoNeighbour (i : Nat) :
    fifoNext i ≠ i ∧ fifoNext i / 32 = i / 32 := by
  unfold fifoNext
  omega

/-- The lookup only observes payload. Each new ordered winner replaces the
    saved pair. Empty, unordered and resident paths consume no saved pair. -/
def observeWinner (s : Slots) (i : Nat) : Nat × Nat :=
  (fifoNext i, (s (fifoNext i)).2)

def resolveHead (s : Slots) (j : Nat) (saved : Nat × Nat)
    (replace fits : Bool) : Nat :=
  if replace && fits && decide (saved.1 = j) then saved.2 else (s j).2

theorem reloadAfterSweep (s : Slots) (j : Nat) (saved : Nat × Nat) (fresh : Bool) :
    resolveHead s j saved fresh false = (s j).2 := by simp [resolveHead]

theorem bypassOnHit (s : Slots) (j : Nat) (saved : Nat × Nat) (fits : Bool) :
    resolveHead s j saved false fits = (s j).2 := by simp [resolveHead]

/-- While no sweep runs, route checks and link changes preserve payloads.
    Any provisional snapshot from that search is safe if the index matches.
    If a sweep was necessary the old snapshot can be arbitrary. -/
theorem checkedSuccessor (before current : Slots) (guess i k t : Nat) (fits : Bool)
    (serial : fits = true → before = current) :
    resolveHead current (fifoNext i) (observeWinner before guess) true fits =
      (place current i k t (fifoNext i)).2 := by
  rw [stationary _ _ _ _ _ (fifoNeighbour i).1]
  cases fits with
  | false => exact reloadAfterSweep _ _ _ _
  | true =>
    rw [serial rfl]
    simp only [resolveHead, observeWinner, Bool.true_and, decide_eq_true_eq]
    split
    · next h => rw [h]
    · rfl

/-- The outcome is based on paid debt and an expired victim, independently
    of the value carried for the following FIFO head. The published cache
    corresponds to the successor after that same debit. -/
theorem pipelineConservation {s : Slots} {d : Nat → Nat} {now : Nat}
    (h : Repays s d now) (before : Slots) (guess i k period : Nat) (fits : Bool)
    (serial : fits = true → before = s)
    (paid : d k ≤ now) (ready : refineHead (s i).2 now ≤ now) :
    Repays (place s i k (now + period)) (updateDue d k (now + period)) now ∧
    resolveHead s (fifoNext i) (observeWinner before guess) true fits
      % 140737488355328 / 32768 =
    (place s i k (now + period) (fifoNext i)).2 % 140737488355328 / 32768 := by
  refine ⟨wordPlacement h k i period paid ready, ?_⟩
  rw [checkedSuccessor before s guess i k (now + period) fits serial]

/-- A 320-byte group partitions the address range. The actual offset
    tables within a group are exhaustively checked from the Java source. -/
theorem distinctPayloadGroups (g h x y : Nat) (apart : g ≠ h)
    (a : x < 320) (b : y < 320) : g*320 + x ≠ h*320 + y := by omega

/-- A staged proposal stores an exact scalar result and retry for a stripe.
    The abstract state here may contain all rows, routing data and the clock. -/
abbrev StageStore (α : Type) := Nat → α
abbrev Proposals (α : Type) := Nat → Option (Nat × α × Nat)

def Accurate {α : Type} (decideOne : α → Nat → α × Nat)
    (s : StageStore α) (q : Proposals α) : Prop :=
  ∀ g req after retry, q g = some (req, after, retry) →
    (after, retry) = decideOne (s g) req

def prepareOne {α : Type} (decideOne : α → Nat → α × Nat) (s : StageStore α)
    (q : Proposals α) (g req : Nat) : Proposals α :=
  fun i => if i = g then some (req, decideOne (s i) req) else q i

theorem stageAccurate {α : Type} {f : α → Nat → α × Nat}
    {s : StageStore α} {q : Proposals α} (h : Accurate f s q) (g req : Nat) :
    Accurate f s (prepareOne f s q g req) := by
  intro i r a t e
  by_cases eq : i = g
  · simp [prepareOne, eq] at e
    rw [← e.1, ← e.2, eq]
  · exact h i r a t (by simpa [prepareOne, eq] using e)

/-- Includes arbitrary scalar calls by callbacks. Clear that stripe before
    the caller is allowed to modify it. All other snapshots stay usable. -/
theorem stageInvalidate {α : Type} {f : α → Nat → α × Nat}
    {s : StageStore α} {q : Proposals α} (h : Accurate f s q) (g : Nat) (v : α) :
    Accurate f (fun i => if i = g then v else s i)
      (fun i => if i = g then none else q i) := by
  intro i r a t e
  by_cases eq : i = g
  · simp [eq] at e
  · simpa [eq] using h i r a t (by simpa [eq] using e)

def takeHead {α : Type} (f : α → Nat → α × Nat) (s : StageStore α)
    (q : Proposals α) (g req : Nat) : α × Nat :=
  match q g with
  | none => f (s g) req
  | some (_, a, t) => (a,t)

theorem stageRefinement {α : Type} {f : α → Nat → α × Nat}
    {s : StageStore α} {q : Proposals α} (h : Accurate f s q) (g req : Nat)
    (head : ∀ r a t, q g = some (r,a,t) → r = req) :
    takeHead f s q g req = f (s g) req := by
  unfold takeHead
  cases e : q g with
  | none => rfl
  | some pair =>
    obtain ⟨r,a,t⟩ := pair
    rw [← head r a t e]
    exact h _ _ _ _ e

/-- For a projected identity, allow arbitrary scheduling of pending work.
    A debit needs an accurate result for the actual FIFO head. -/
theorem stageConservation {U p e : Nat} {s t : State}
    (tr : Delivery U s t p e) (safe : Safe 1 U 0 s)
    {f : State → Nat → State × Nat} {book : StageStore State} {q : Proposals State}
    (h : Accurate f book q) (g req : Nat) (current : book g = t)
    (head : ∀ r a delay, q g = some (r,a,delay) → r = req)
    (step : Step 1 U 0 t (f t req).1)
    (charge : (f t req).1.spent = t.spent + U) :
    let v := (takeHead f book q g req).1
    Safe 1 U 0 v ∧ (p+1+e)*U + (1*U-v.debt) + s.earned ≤ (1*U-s.debt) + v.earned := by
  rw [stageRefinement h g req head, current]
  exact dispatchConservation (.debit tr step charge) safe

theorem stagedClock (clock cost elapsed : Nat) :
    clock + min elapsed (2*cost) =
      (if elapsed = 0 then clock else clock + min elapsed (2*cost)) := by
  split <;> omega

/-- Track one pending descriptor pair. The stripe state includes routing and
    debit rows. Changes from earlier commits or callbacks must invalidate
    observations of that stripe. A collision starts in scalar mode. -/
inductive ThreeHistory {α β : Type} (readPair : α → β) (stripe : Nat) (saved : β) :
    α → Bool → Prop
  | observe (s : α) (h : saved = readPair s) : ThreeHistory readPair stripe saved s true
  | fallback (s : α) : ThreeHistory readPair stripe saved s false
  | event {s : α} {live : Bool} (past : ThreeHistory readPair stripe saved s live)
      (writer : Nat) (v : α) : ThreeHistory readPair stripe saved
        (if writer = stripe then v else s) (if writer = stripe then false else live)

theorem threeFresh {α β : Type} {readPair : α → β} {stripe : Nat} {saved : β}
    {s : α} {live : Bool} (past : ThreeHistory readPair stripe saved s live) :
    live = true → saved = readPair s := by
  induction past with
  | observe _ h => exact fun _ => h
  | fallback _ => simp
  | event _ writer _ ih =>
    by_cases e : writer = stripe
    · simp [e]
    · simpa [e] using ih

theorem threeNoTranslation (clock cost elapsed limit : Nat)
    (guard : clock < limit - 2*cost) :
    clock + min elapsed (2*cost) < limit := by omega

/-- The clock advances only at the front. A rewrite, a marked reserve
    or an invalidated observation requires a fresh read. -/
def threeRead {α β : Type} (readPair : α → β) (after : α) (saved : β)
    (live reuse : Bool) : β :=
  if live && reuse then saved else readPair after

theorem threeRefines {α β γ : Type} {readPair : α → β} {stripe : Nat} {saved : β}
    {before after : α} {live reuse : Bool}
    (past : ThreeHistory readPair stripe saved before live)
    (stable : reuse = true → readPair before = readPair after)
    (finish : α → β → γ) :
    finish after (threeRead readPair after saved live reuse) =
      finish after (readPair after) := by
  cases live <;> cases reuse <;> simp [threeRead]
  rw [threeFresh past rfl, stable rfl]

/-- Project any number of triples, scalar tails and callback events onto
    one identity. A zero delay requires an actual unit charge. Refill steps
    precede the decision. An exception can stop after any prefix. -/
inductive ThreeRun (U : Nat) : State → State → Nat → Nat → Prop
  | start (s) : ThreeRun U s s 0 0
  | scalar {s t v p d} : ThreeRun U s t p d → Step 1 U 0 t v → ThreeRun U s v p d
  | checked {s t p d} {α β : Type} {readPair : α → β} {stripe : Nat} {saved : β}
      {before after : α} {live reuse : Bool}
      (past : ThreeHistory readPair stripe saved before live)
      (stable : reuse = true → readPair before = readPair after)
      (finish : α → β → State × Nat)
      (prior : ThreeRun U s t p d)
      (scalarStep : Step 1 U 0 t (finish after (readPair after)).1)
      (debit : (finish after (readPair after)).2 = 0 →
        (finish after (readPair after)).1.spent = t.spent + U) :
      ThreeRun U s (finish after (threeRead readPair after saved live reuse)).1
        (if (finish after (threeRead readPair after saved live reuse)).2 = 0 then p+1 else p) d
  | execute {s t p d} : ThreeRun U s t (p+1) d → ThreeRun U s t p (d+1)
  | abandon {s t p d} : ThreeRun U s t (p+1) d → ThreeRun U s t p d

theorem threeErases {U p d : Nat} {s t : State} (tr : ThreeRun U s t p d) :
    Delivery U s t p d := by
  induction tr with
  | start => exact .start _
  | scalar _ step ih => exact .step ih step
  | checked past stable finish _ step debit ih =>
    rw [threeRefines past stable finish]
    split
    · rename_i ok
      exact .debit ih step (debit ok)
    · exact .step ih step
  | execute _ ih => exact .execute ih
  | abandon _ ih => exact .abandon ih

theorem threeConservation {U p d : Nat} {s t : State} (tr : ThreeRun U s t p d)
    (safe : Safe 1 U 0 s) :
    Safe 1 U 0 t ∧ (p+d)*U + (1*U-t.debt) + s.earned ≤
      (1*U-s.debt) + t.earned :=
  dispatchConservation (threeErases tr) safe

/-- A physical group has five lines of 32 halfwords. For rows 30 and 31
    the two high halfwords, two low halfwords and fragment use the five
    spare words. Rotation and independent stores are checked as bit vectors. -/
def blockCell (i part : Nat) : Nat :=
  if i < 30 then (i / 6)*32 +
    (if part < 4 then (i % 6)*4 + part else 24 + i % 6)
  else if part < 2 then (if i = 30 then 62 else 30) + part
  else if part < 4 then (if i = 30 then 158 else 126) + (part-2)
  else if i = 30 then 94 else 95

theorem blockBounds {i p : Nat} (hi : i < 32) (hp : p < 5) :
    blockCell i p < 160 := by
  unfold blockCell
  (repeat' split) <;> omega

theorem blockSameLine {i p : Nat} (hi : i < 30) (hp : p < 5) :
    blockCell i p / 32 = i / 6 := by
  unfold blockCell
  (repeat' split) <;> omega

set_option maxHeartbeats 2000000 in
theorem blockSeparate {i j p q : Nat} (hi : i < 32) (hj : j < 32)
    (hp : p < 5) (hq : q < 5) (eq : blockCell i p = blockCell j q) :
    i = j ∧ p = q := by
  have groups : i / 6 = j / 6 ∨ 30 ≤ i ∨ 30 ≤ j := by
    by_cases a : i < 30
    · by_cases b : j < 30
      · left
        rw [← blockSameLine a hp, eq, blockSameLine b hq]
      · omega
    · omega
  unfold blockCell at eq
  (repeat' split at eq) <;> omega

/-- A physical read of the 32 high deadline bits. The other half of the
    rotated word contains the low deadline and remaining key bits. -/
def blockFloor (raw : Nat) := (raw / 32768) % 4294967296

theorem blockHighExact (row : Nat) :
    blockFloor row = row % 140737488355328 / 32768 := by
  unfold blockFloor
  omega

theorem blockConservation {s : Slots} {d : Nat → Nat} {now : Nat}
    (h : Repays s d now) (k i period : Nat)
    (paid : d k ≤ now) (ready : refineHead (s i).2 now ≤ now) :
    Repays (place s i k (now + period)) (updateDue d k (now + period)) now ∧
    blockFloor (s (fifoNext i)).2 =
      (place s i k (now + period) (fifoNext i)).2 % 140737488355328 / 32768 := by
  refine ⟨wordPlacement h k i period paid ready, ?_⟩
  rw [stationary _ _ _ _ _ (fifoNeighbour i).1]
  exact blockHighExact _

/-- A route bit fixes one nonzero rotation and one destination for a home. -/
def routedSet (n h step : Nat) :=
  if h + step < n then h + step else h + step - n

def routedOwner (n dest step : Nat) :=
  if dest < step then dest + n - step else dest - step

theorem routedInverse {n h step : Nat} (hh : h < n) (lo : 0 < step) (hi : step < n) :
    routedSet n h step < n ∧ routedSet n h step ≠ h ∧
    routedOwner n (routedSet n h step) step = h := by
  unfold routedOwner routedSet
  (repeat' split) <;> omega

/-- Physical membership includes expired rows until overwrite. Only the
    destination header can hold another witness for this home and bit. -/
def routedPresent (rows : Nat → Option Nat) (bit : Nat) : Prop :=
  ∃ j, rows j = some bit

def routedWrite (rows : Nat → Option Nat) (victim : Nat) (fresh : Option Nat) :=
  fun j => if j = victim then fresh else rows j

def routedUpdate (rows : Nat → Option Nat) (visible : Nat → Prop)
    (victim : Nat) (fresh : Option Nat) (bit : Nat) : Prop :=
  fresh = some bit ∨
    if rows victim = some bit then (∃ j, j ≠ victim ∧ rows j = some bit)
    else visible bit

theorem routedExact {rows : Nat → Option Nat} {visible : Nat → Prop}
    (exactBefore : ∀ b, visible b ↔ routedPresent rows b)
    (victim : Nat) (fresh : Option Nat) (b : Nat) :
    routedUpdate rows visible victim fresh b ↔
      routedPresent (routedWrite rows victim fresh) b := by
  unfold routedUpdate routedPresent routedWrite
  constructor
  · rintro (h | h)
    · exact ⟨victim, by simp [h]⟩
    · split at h
      · obtain ⟨j, ne, hit⟩ := h
        exact ⟨j, by simp [ne, hit]⟩
      · next no =>
          obtain ⟨j, hit⟩ := (exactBefore b).mp h
          have ne : j ≠ victim := by intro a; exact no (a ▸ hit)
          exact ⟨j, by simp [ne, hit]⟩
  · rintro ⟨j, hit⟩
    split at hit
    · exact Or.inl hit
    · next ne =>
        right
        split
        · exact ⟨j,ne,hit⟩
        · exact (exactBefore b).mpr ⟨j,hit⟩

theorem routedSame {rows : Nat → Option Nat} {visible : Nat → Prop}
    (exactBefore : ∀ b, visible b ↔ routedPresent rows b) (victim b : Nat) :
    routedUpdate rows visible victim (rows victim) b ↔ visible b := by
  rw [routedExact exactBefore, exactBefore]
  have same : routedWrite rows victim (rows victim) = rows := by
    funext j
    simp only [routedWrite]
    split
    · next e => rw [e]
    · rfl
  rw [same]

/-- The tag comparison covers the home, all flagged matching alternatives
    and the marked reserve. No test for room may short-circuit that search.
    The chosen slot can also be a reserve slot on ordinary exhaustion. -/
theorem routedConservation {s : Slots} {d : Nat → Nat} {now : Nat}
    (h : Repays s d now) (k i period : Nat)
    (home extra : Nat → Prop) (bucket : Nat → Nat)
    (rows : Nat → Option Nat) (visible : Nat → Prop)
    (marks : ∀ b, visible b ↔ routedPresent rows b)
    (layout : ∀ j, (s j).1 = k → now < (s j).2 →
      home j ∨ extra j ∨ rows j = some (bucket j))
    (checked : ∀ j, (s j).1 = k →
      (home j ∨ extra j ∨ visible (bucket j)) → (s j).2 ≤ now)
    (ready : refineHead (s i).2 now ≤ now) :
    Repays (place s i k (now + period)) (updateDue d k (now + period)) now := by
  apply wordPlacement h k i period _ ready
  by_cases busy : now < d k
  · obtain ⟨j, found⟩ := (h k _ busy).mp rfl
    have key : (s j).1 = k := by simp [found]
    have active : now < (s j).2 := by simpa [found] using busy
    have seen : home j ∨ extra j ∨ visible (bucket j) := by
      rcases layout j key active with a | a | a
      · exact Or.inl a
      · exact Or.inr (Or.inl a)
      · exact Or.inr (Or.inr ((marks _).mpr ⟨j,a⟩))
    exact False.elim ((Nat.not_lt_of_le (checked j key seen)) active)
  · omega

theorem routedReserveGeometry (home g slot : Nat) (valid : home < g) (small : slot < 96) :
    (home/512)*192+2*slot+1 < ((g+511)/512)*192 := by omega

/-- The first fit reserve uses a persistent writer bit. A zero below
    a live row would make early termination unsafe. -/
def prefixSafe (used : Nat → Prop) (due : Nat → Nat) : Prop :=
  ∀ j, 0 < due j → ∀ i, i ≤ j → used i

theorem prefixInit : prefixSafe (fun _ => False) (fun _ => 0) := by
  intro j live
  change 0 < (0 : Nat) at live
  omega

theorem prefixInstall {used : Nat → Prop} {due : Nat → Nat} {slot now t : Nat}
    (safe : prefixSafe used due)
    (first : ∀ i, i < slot → now < due i) :
    prefixSafe (fun i => i = slot ∨ used i)
      (fun i => if i = slot then t else due i) := by
  intro j live i le
  by_cases e : i = slot
  · exact Or.inl e
  right
  change 0 < (if j = slot then t else due j) at live
  split at live
  · next eq =>
      have before : i < slot := by omega
      exact safe i (Nat.lt_of_le_of_lt (Nat.zero_le now) (first i before)) i (Nat.le_refl i)
  · exact safe j live i le

theorem prefixRebase {used : Nat → Prop} {due : Nat → Nat}
    (safe : prefixSafe used due) (delta : Nat) :
    prefixSafe used (fun i => due i - delta) := by
  intro j live
  change 0 < due j - delta at live
  exact safe j (by omega)

theorem prefixStop {used : Nat → Prop} {due : Nat → Nat}
    (safe : prefixSafe used due) (i : Nat) (stop : ¬used i) :
    ∀ j, i ≤ j → due j = 0 := by
  intro j after
  by_cases h : 0 < due j
  · exact False.elim (stop (safe j h i after))
  · omega

theorem prefixRenew {used : Nat → Prop} {due : Nat → Nat} {slot t : Nat}
    (safe : prefixSafe used due) (present : 0 < due slot) :
    prefixSafe used (fun i => if i = slot then t else due i) := by
  intro j live i le
  change 0 < (if j = slot then t else due j) at live
  split at live
  · next eq => exact safe slot present i (eq ▸ le)
  · exact safe j live i le

end RatebraidFormal.Packed
#print axioms RatebraidFormal.Packed.valid
#print axioms RatebraidFormal.Packed.tickAligned
#print axioms RatebraidFormal.Packed.roundedAnchor
#print axioms RatebraidFormal.Packed.preserves
#print axioms RatebraidFormal.Packed.conservation
#print axioms RatebraidFormal.Packed.translate
#print axioms RatebraidFormal.Packed.quotientIdentity
#print axioms RatebraidFormal.Packed.drain
#print axioms RatebraidFormal.Packed.timelyReturn
#print axioms RatebraidFormal.Packed.maximal
#print axioms RatebraidFormal.Packed.card
#print axioms RatebraidFormal.Packed.overload
#print axioms RatebraidFormal.Packed.capacity
#print axioms RatebraidFormal.Packed.rollingRecovery
#print axioms RatebraidFormal.Packed.headroom
#print axioms RatebraidFormal.Packed.wallEquivalent
#print axioms RatebraidFormal.Packed.zeroByte
#print axioms RatebraidFormal.Packed.splitTag
#print axioms RatebraidFormal.Packed.scaledIdentity
#print axioms RatebraidFormal.Packed.busyHead
#print axioms RatebraidFormal.Packed.checkedReuse
#print axioms RatebraidFormal.Packed.coldInsert
#print axioms RatebraidFormal.Packed.routeEmpty
#print axioms RatebraidFormal.Packed.routeInsert
#print axioms RatebraidFormal.Packed.routeRemove
#print axioms RatebraidFormal.Packed.routeReplace
#print axioms RatebraidFormal.Packed.routeVisible
#print axioms RatebraidFormal.Packed.routeConservation
#print axioms RatebraidFormal.Packed.routeCapacity
#print axioms RatebraidFormal.Packed.routeWord
#print axioms RatebraidFormal.Packed.suffixIdentity
#print axioms RatebraidFormal.Packed.suffixBlocks
#print axioms RatebraidFormal.Packed.suffixRestore
#print axioms RatebraidFormal.Packed.siblingStillVisible
#print axioms RatebraidFormal.Packed.guardedDebit
#print axioms RatebraidFormal.Packed.denseCommit
#print axioms RatebraidFormal.Packed.reciprocalBlock
#print axioms RatebraidFormal.Packed.productFits
#print axioms RatebraidFormal.Packed.localMove
#print axioms RatebraidFormal.Packed.localFits
#print axioms RatebraidFormal.Packed.clockShift
#print axioms RatebraidFormal.Packed.descriptorFields
#print axioms RatebraidFormal.Packed.disjointPayload
#print axioms RatebraidFormal.Packed.cachedVictim
#print axioms RatebraidFormal.Packed.localConservation
#print axioms RatebraidFormal.Packed.reciprocalBound
#print axioms RatebraidFormal.Packed.orderedAppend
#print axioms RatebraidFormal.Packed.rotateCache
#print axioms RatebraidFormal.Packed.boundedClock
#print axioms RatebraidFormal.Packed.regionInverse
#print axioms RatebraidFormal.Packed.regionalTag
#print axioms RatebraidFormal.Packed.pairDigits
#print axioms RatebraidFormal.Packed.pairEdit
#print axioms RatebraidFormal.Packed.routeDescriptor
#print axioms RatebraidFormal.Packed.prefixHead
#print axioms RatebraidFormal.Packed.routeId
#print axioms RatebraidFormal.Packed.physicalDigit
#print axioms RatebraidFormal.Packed.perChoiceVisible
#print axioms RatebraidFormal.Packed.windowRefinement
#print axioms RatebraidFormal.Packed.windowConservation
#print axioms RatebraidFormal.Packed.sameOwner
#print axioms RatebraidFormal.Packed.ownerIsolation
#print axioms RatebraidFormal.Packed.projection
#print axioms RatebraidFormal.Packed.ownedConservation
#print axioms RatebraidFormal.Packed.lineTag
#print axioms RatebraidFormal.Packed.lineFields
#print axioms RatebraidFormal.Packed.lineDisjoint
#print axioms RatebraidFormal.Packed.lineStorage
#print axioms RatebraidFormal.Packed.clockClamp
#print axioms RatebraidFormal.Packed.mailboxBalance
#print axioms RatebraidFormal.Packed.deliveredBound
#print axioms RatebraidFormal.Packed.bucketExact
#print axioms RatebraidFormal.Packed.primaryNegative
#print axioms RatebraidFormal.Packed.recountInverse
#print axioms RatebraidFormal.Packed.choiceFields
#print axioms RatebraidFormal.Packed.displacedDebt
#print axioms RatebraidFormal.Packed.cursorDistance
#print axioms RatebraidFormal.Packed.executionCredits
#print axioms RatebraidFormal.Packed.dispatchConservation
#print axioms RatebraidFormal.Packed.shiftPermutation
#print axioms RatebraidFormal.Packed.shiftPreserves
#print axioms RatebraidFormal.Packed.sortedHole
#print axioms RatebraidFormal.Packed.ringIndex
#print axioms RatebraidFormal.Packed.stationary
#print axioms RatebraidFormal.Packed.exactPlacement
#print axioms RatebraidFormal.Packed.exactAdvance
#print axioms RatebraidFormal.Packed.exactRebase
#print axioms RatebraidFormal.Packed.missIsPaid
#print axioms RatebraidFormal.Packed.reserveGeometry
#print axioms RatebraidFormal.Packed.reserveByte
#print axioms RatebraidFormal.Packed.eraseReads
#print axioms RatebraidFormal.Packed.prefetchedConservation
#print axioms RatebraidFormal.Packed.residueExact
#print axioms RatebraidFormal.Packed.fifoSlide
#print axioms RatebraidFormal.Packed.sweepDue
#print axioms RatebraidFormal.Packed.sweepRepays
#print axioms RatebraidFormal.Packed.markRetire
#print axioms RatebraidFormal.Packed.markReplace
#print axioms RatebraidFormal.Packed.descriptorStable
#print axioms RatebraidFormal.Packed.encodedRepays
#print axioms RatebraidFormal.Packed.candidateRead
#print axioms RatebraidFormal.Packed.firstWordCurrent
#print axioms RatebraidFormal.Packed.headFloorExact
#print axioms RatebraidFormal.Packed.headSlide
#print axioms RatebraidFormal.Packed.headReady
#print axioms RatebraidFormal.Packed.headRanking
#print axioms RatebraidFormal.Packed.wordPlacement
#print axioms RatebraidFormal.Packed.fifoNeighbour
#print axioms RatebraidFormal.Packed.reloadAfterSweep
#print axioms RatebraidFormal.Packed.bypassOnHit
#print axioms RatebraidFormal.Packed.checkedSuccessor
#print axioms RatebraidFormal.Packed.pipelineConservation
#print axioms RatebraidFormal.Packed.distinctPayloadGroups
#print axioms RatebraidFormal.Packed.stageAccurate
#print axioms RatebraidFormal.Packed.stageInvalidate
#print axioms RatebraidFormal.Packed.stageRefinement
#print axioms RatebraidFormal.Packed.stageConservation
#print axioms RatebraidFormal.Packed.stagedClock
#print axioms RatebraidFormal.Packed.threeFresh
#print axioms RatebraidFormal.Packed.threeNoTranslation
#print axioms RatebraidFormal.Packed.threeRefines
#print axioms RatebraidFormal.Packed.threeErases
#print axioms RatebraidFormal.Packed.threeConservation
#print axioms RatebraidFormal.Packed.blockBounds
#print axioms RatebraidFormal.Packed.blockSameLine
#print axioms RatebraidFormal.Packed.blockSeparate
#print axioms RatebraidFormal.Packed.blockHighExact
#print axioms RatebraidFormal.Packed.blockConservation
#print axioms RatebraidFormal.Packed.routedInverse
#print axioms RatebraidFormal.Packed.routedExact
#print axioms RatebraidFormal.Packed.routedSame
#print axioms RatebraidFormal.Packed.routedConservation
#print axioms RatebraidFormal.Packed.routedReserveGeometry
#print axioms RatebraidFormal.Packed.prefixInit
#print axioms RatebraidFormal.Packed.prefixInstall
#print axioms RatebraidFormal.Packed.prefixRebase
#print axioms RatebraidFormal.Packed.prefixStop
#print axioms RatebraidFormal.Packed.prefixRenew
