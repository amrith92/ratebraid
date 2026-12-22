import Std

/- The physical page mapping is an exclusive partial injection. A policy's
   private exact state and cold estimate are independent of this mapping.
   Integer deadline units include fractional residues. These lemmas refine
   page lifecycle steps, rather than the entire JVM lock implementation. -/
namespace SharedMemory

abbrev Policy := Nat
abbrev Page := Nat
abbrev Slot := Nat
abbrev Key := Nat
abbrev Entry := Key × Nat
abbrev Mapping := Policy → Page → Option Page

def Exclusive (m : Mapping) : Prop :=
  ∀ p q i j a, m p i = some a → m q j = some a → p = q ∧ i = j

def assign (m : Mapping) (p : Policy) (i : Page) (a : Option Page) : Mapping :=
  fun q j => if q = p ∧ j = i then a else m q j

theorem borrow_exclusive (m : Mapping) (p i a : Nat)
    (h : Exclusive m) (free : ∀ q j, m q j ≠ some a) :
    Exclusive (assign m p i (some a)) := by
  intro q r j k b hq hr
  by_cases x : q = p ∧ j = i <;> by_cases y : r = p ∧ k = i
  · exact ⟨x.1.trans y.1.symm, x.2.trans y.2.symm⟩
  · simp [assign, x] at hq
    subst b
    exact False.elim (free r k (by simpa [assign, y] using hr))
  · simp [assign, y] at hr
    subst b
    exact False.elim (free q j (by simpa [assign, x] using hq))
  · exact h q r j k b (by simpa [assign, x] using hq) (by simpa [assign, y] using hr)

theorem release_exclusive (m : Mapping) (p i : Nat) (h : Exclusive m) :
    Exclusive (assign m p i none) := by
  intro q r j k b hq hr
  by_cases x : q = p ∧ j = i
  · simp [assign, x] at hq
  by_cases y : r = p ∧ k = i
  · simp [assign, y] at hr
  exact h q r j k b (by simpa [assign, x] using hq) (by simpa [assign, y] using hr)

theorem mapping_isolation (m : Mapping) (p q i j : Nat) (a : Option Page)
    (other : q ≠ p) : assign m p i a q j = m q j := by
  simp [assign, other]

theorem released_page_unmapped (m : Mapping) (p i a : Nat)
    (h : Exclusive m) (owned : m p i = some a) :
    ∀ q j, assign m p i none q j ≠ some a := by
  intro q j eq
  by_cases x : q = p ∧ j = i
  · simp [assign, x] at eq
  · exact x (h q p j i a (by simpa [assign, x] using eq) owned)

def writePage (physical : Page → Slot → Option Entry) (a : Page)
    (new : Slot → Option Entry) : Page → Slot → Option Entry :=
  fun b s => if b = a then new s else physical b s

def readPage (m : Mapping) (physical : Page → Slot → Option Entry)
    (p i s : Nat) : Option Entry :=
  match m p i with
  | none => none
  | some a => physical a s

theorem write_isolation (m : Mapping) (physical : Page → Slot → Option Entry)
    (p q i j a s : Nat) (new : Slot → Option Entry)
    (h : Exclusive m) (owned : m p i = some a) (other : q ≠ p) :
    readPage m (writePage physical a new) q j s = readPage m physical q j s := by
  cases hm : m q j with
  | none => simp [readPage, hm]
  | some b =>
    have distinct : b ≠ a := by
      intro eq; subst b
      exact other (h q p j i a hm owned).1
    simp [readPage, hm, writePage, distinct]

theorem release_other_read (m : Mapping) (physical : Page → Slot → Option Entry)
    (p q i j a s : Nat) (h : Exclusive m) (owned : m p i = some a) (other : q ≠ p) :
    readPage (assign m p i none) (writePage physical a (fun _ => none)) q j s =
      readPage m physical q j s := by
  rw [← write_isolation m physical p q i j a s (fun _ => none) h owned other]
  simp [readPage, mapping_isolation m p q i j none other]

theorem borrow_empty (m : Mapping) (physical : Page → Slot → Option Entry)
    (p i a s : Nat) :
    readPage (assign m p i (some a)) (writePage physical a (fun _ => none)) p i s = none := by
  simp [readPage, assign, writePage]

-- A recovered exact entry can fall back to *any* conservative cold estimate.
def authority (now : Nat) (exact : Option Nat) (cold : Nat) : Nat :=
  match exact with
  | some d => if now < d then d else cold
  | none => cold

def safe (now truth : Nat) (exact : Option Nat) (cold : Nat) : Prop :=
  max now truth ≤ max now (authority now exact cold)

theorem expired_release_conservation (now truth deadline cold : Nat)
    (expired : deadline ≤ now) (h : safe now truth (some deadline) cold) :
    safe now truth none cold := by
  simpa [safe, authority, Nat.not_lt_of_ge expired] using h

-- The scan's universal recovered-entry condition suffices for any page size.
theorem release_recovered_page (now : Nat) (truth cold : Slot → Nat)
    (exact : Slot → Option Nat)
    (expired : ∀ s d, exact s = some d → d ≤ now)
    (h : ∀ s, safe now (truth s) (exact s) (cold s)) :
    ∀ s, safe now (truth s) none (cold s) := by
  intro s
  cases he : exact s with
  | none => simpa [he] using h s
  | some d =>
    exact expired_release_conservation now (truth s) d (cold s) (expired s d he) (by simpa [he] using h s)

theorem empty_borrow_conservation (now truth cold : Nat)
    (h : safe now truth none cold) : safe now truth none cold := h

theorem reserve_and_cold_isolation (before after : Policy → Key → Nat)
    (p q : Policy) (unchanged : ∀ r k, r ≠ p → after r k = before r k)
    (other : q ≠ p) (k : Key) : after q k = before q k := unchanged q k other

-- If allocation fails, the caller publishes the prepared debit to the
-- policy-local overflow sketch. This lemma uses the established min-of-max
-- publication postcondition (the Java sketch is not a page allocator).
theorem failed_borrow_spill_conservation (now truth prepared estimate cap : Nat)
    (truthBound : max now truth + 1 ≤ prepared)
    (estimateBound : prepared ≤ estimate) (grant : prepared ≤ now + cap) :
    max now truth + 1 ≤ now + cap ∧
      safe now (max now truth + 1) none estimate := by
  constructor
  · omega
  · simp [safe, authority]
    omega

theorem prepared_composed_conservation (now : Nat)
    (truth prepared cap : Policy → Nat)
    (targets : List Policy)
    (sound : ∀ p ∈ targets, max now (truth p) + 1 ≤ prepared p)
    (allowed : ∀ p ∈ targets, prepared p ≤ now + cap p) :
    ∀ p ∈ targets, max now (truth p) + 1 ≤ now + cap p := by
  intro p hp
  exact Nat.le_trans (sound p hp) (allowed p hp)

-- A segment is a dense prefix. The tail index is the new length after
-- removing a recovered record. Equality includes the full deadline residue.
def moveTail (a : Slot → Entry) (hole tail : Slot) : Slot → Entry :=
  fun i => if i = hole then a tail else a i

def contains (a : Slot → Entry) (size : Nat) (e : Entry) : Prop :=
  ∃ i, i < size ∧ a i = e

theorem compact_live_iff (a : Slot → Entry) (hole tail now : Nat) (e : Entry)
    (inside : hole ≤ tail) (expired : (a hole).2 ≤ now) (live : now < e.2) :
    contains (moveTail a hole tail) tail e ↔ contains a (tail + 1) e := by
  constructor
  · rintro ⟨i, hi, he⟩
    by_cases h : i = hole
    · exact ⟨tail, by omega, by simpa [moveTail, h] using he⟩
    · exact ⟨i, by omega, by simpa [moveTail, h] using he⟩
  · rintro ⟨i, hi, he⟩
    have ne : i ≠ hole := by
      intro h
      rw [h] at he
      rw [he] at expired
      omega
    by_cases last : i = tail
    · exact ⟨hole, by omega, by simp [moveTail, ← last, he]⟩
    · exact ⟨i, by omega, by simp [moveTail, ne, he]⟩

theorem compact_injective (a : Slot → Entry) (hole tail : Nat)
    (unique : ∀ i j, i ≤ tail → j ≤ tail → (a i).1 = (a j).1 → i = j) :
    ∀ i j, i < tail → j < tail →
      (moveTail a hole tail i).1 = (moveTail a hole tail j).1 → i = j := by
  intro i j hi hj eq
  by_cases x : i = hole <;> by_cases y : j = hole <;> simp [moveTail, x, y] at eq
  · omega
  · have := unique tail j (by omega) (by omega) eq
    omega
  · have := unique i tail (by omega) (by omega) eq
    omega
  · exact unique i j (by omega) (by omega) eq

theorem append_preserves_prefix (a : Slot → Entry) (n : Nat) (fresh e : Entry) :
    contains (fun i => if i = n then fresh else a i) (n + 1) e ↔
      contains a n e ∨ fresh = e := by
  constructor
  · rintro ⟨i, hi, he⟩
    by_cases x : i = n
    · exact Or.inr (by simpa [x] using he)
    · exact Or.inl ⟨i, by omega, by simpa [x] using he⟩
  · rintro (⟨i, hi, he⟩ | he)
    · exact ⟨i, by omega, by simp [Nat.ne_of_lt hi, he]⟩
    · exact ⟨n, by omega, by simp [he]⟩

-- At a page boundary, every retained slot precedes the released page.
theorem tail_release_disjoint (width page i : Nat) (h : i < page * width) :
    i / width < page := by
  have pos : 0 < width := by
    apply Nat.pos_of_ne_zero
    intro hz
    have : width = 0 := hz
    simp [this] at h
  exact (Nat.div_lt_iff_lt_mul pos).mpr h

theorem packed_waste_bound (pages width size : Nat)
    (widthPos : 0 < width) (upper : size ≤ pages * width)
    (minimal : pages = 0 ∨ (pages - 1) * width < size) :
    pages * width - size < width ∧ size + (pages * width - size) = pages * width := by
  cases pages with
  | zero => simp at upper; simp [upper, widthPos]
  | succ p =>
    simp at minimal
    rw [Nat.succ_mul] at upper ⊢
    omega

theorem compact_other_read (m : Mapping) (physical : Page → Slot → Option Entry)
    (p q hole tail j a b s : Nat) (repaired : Slot → Option Entry)
    (h : Exclusive m) (dst : m p hole = some a) (src : m p tail = some b)
    (other : q ≠ p) :
    readPage (assign m p tail none)
        (writePage (writePage physical a repaired) b (fun _ => none)) q j s =
      readPage m physical q j s := by
  rw [release_other_read m _ p q tail j b s h src other]
  exact write_isolation m physical p q hole j a s repaired h dst other

end SharedMemory

#print axioms SharedMemory.borrow_exclusive
#print axioms SharedMemory.release_exclusive
#print axioms SharedMemory.mapping_isolation
#print axioms SharedMemory.released_page_unmapped
#print axioms SharedMemory.write_isolation
#print axioms SharedMemory.release_other_read
#print axioms SharedMemory.borrow_empty
#print axioms SharedMemory.expired_release_conservation
#print axioms SharedMemory.release_recovered_page
#print axioms SharedMemory.empty_borrow_conservation
#print axioms SharedMemory.reserve_and_cold_isolation
#print axioms SharedMemory.failed_borrow_spill_conservation
#print axioms SharedMemory.prepared_composed_conservation
#print axioms SharedMemory.compact_live_iff
#print axioms SharedMemory.compact_injective
#print axioms SharedMemory.append_preserves_prefix
#print axioms SharedMemory.tail_release_disjoint
#print axioms SharedMemory.packed_waste_bound
#print axioms SharedMemory.compact_other_read

/- One integer time unit includes the full fractional residue. A key's
   footprint is any set of bits, including fully colliding footprints. -/
namespace SharedMemory

abbrev Mask := Key → Nat → Prop

structure Bank where
  bits : Nat → Prop
  stop : Nat

def bankCovers (m : Mask) (b : Bank) (k : Key) (d : Nat) : Prop :=
  d ≤ b.stop ∧ ∀ i, m k i → b.bits i

def overflowSafe (m : Mask) (cur prev : Bank) (now : Nat) (debt : Key → Nat) : Prop :=
  ∀ k, now < debt k → bankCovers m cur k (debt k) ∨ bankCovers m prev k (debt k)

def bankAdd (m : Mask) (b : Bank) (k : Key) (d : Nat) : Bank :=
  ⟨fun i => b.bits i ∨ m k i, d⟩

def bankRecord (debt : Key → Nat) (k : Key) (d : Nat) : Key → Nat :=
  fun j => if j = k then d else debt j

theorem append_safe (m : Mask) (a b : Bank) (now d k : Nat) (debt : Key → Nat)
    (s : overflowSafe m a b now debt) (later : a.stop ≤ d) :
    overflowSafe m (bankAdd m a k d) b now (bankRecord debt k d) := by
  intro j hj
  by_cases h : j = k
  · subst j
    exact Or.inl ⟨by simp [bankRecord, bankAdd], fun _ hi => Or.inr hi⟩
  · simp only [bankRecord, if_neg h] at hj ⊢
    rcases s j hj with live | live
    · exact Or.inl ⟨Nat.le_trans live.1 later, fun i hi => Or.inl (live.2 i hi)⟩
    · exact Or.inr live

theorem rotate_safe (m : Mask) (a b : Bank) (now d k : Nat) (debt : Key → Nat)
    (s : overflowSafe m a b now debt) (clear : b.stop ≤ now) :
    overflowSafe m ⟨m k, d⟩ a now (bankRecord debt k d) := by
  intro j hj
  by_cases h : j = k
  · subst j
    exact Or.inl ⟨by simp [bankRecord], fun _ hi => hi⟩
  · simp only [bankRecord, if_neg h] at hj ⊢
    rcases s j hj with live | live
    · exact Or.inr live
    · exact False.elim (Nat.not_le_of_lt hj (Nat.le_trans live.1 clear))

def bankShift (b : Bank) (origin : Nat) : Bank := ⟨b.bits, b.stop - origin⟩

theorem shift_safe (m : Mask) (a b : Bank) (now o : Nat) (debt : Key → Nat)
    (s : overflowSafe m a b now debt) :
    overflowSafe m (bankShift a o) (bankShift b o) (now - o) (fun k => debt k - o) := by
  intro k h
  change now - o < debt k - o at h
  have hl : now < debt k := by omega
  rcases s k hl with live | live
  · exact Or.inl ⟨Nat.sub_le_sub_right live.1 o, live.2⟩
  · exact Or.inr ⟨Nat.sub_le_sub_right live.1 o, live.2⟩

theorem miss_safe (m : Mask) (a b : Bank) (now k : Nat) (debt : Key → Nat)
    (s : overflowSafe m a b now debt) (order : b.stop ≤ a.stop)
    (miss : a.stop ≤ now ∨ (¬ bankCovers m a k (now+1) ∧ ¬ bankCovers m b k (now+1))) :
    debt k ≤ now := by
  apply Nat.le_of_not_lt
  intro h
  rcases s k h with live | live
  · rcases miss with expired | absent
    · exact Nat.not_le_of_lt h (Nat.le_trans live.1 expired)
    · exact absent.1 ⟨Nat.le_trans h live.1, live.2⟩
  · rcases miss with expired | absent
    · exact Nat.not_le_of_lt h (Nat.le_trans live.1 (Nat.le_trans order expired))
    · exact absent.2 ⟨Nat.le_trans h live.1, live.2⟩

theorem turn_is_safe (prevStop first now interval : Nat)
    (order : prevStop ≤ first + interval) (turn : first + interval ≤ now) :
    prevStop ≤ now := Nat.le_trans order turn

theorem cohort_expiry (first t last interval : Nat)
    (start : first ≤ t) (finish : t ≤ last) (window : last < first + interval) :
    t + interval ≤ last + interval ∧ last + interval < t + 2 * interval := by omega

#print axioms append_safe
#print axioms rotate_safe
#print axioms shift_safe
#print axioms miss_safe
#print axioms turn_is_safe
#print axioms cohort_expiry
end SharedMemory

namespace SharedMemory

/- Per-owner overflow represented by a tag map and the upper bound from
   the rotating banks. Tag is deliberately arbitrary, including a single tag for every key.
   Times encode the whole virtual clock and its full fractional part. -/
def fineSafe (tag fine bank debt : Key → Nat) (now : Nat) : Prop :=
  ∀ k, debt k ≤ max now (max (fine (tag k)) (bank k))

def raiseAt (f : Key → Nat) (i d : Nat) : Key → Nat :=
  fun j => if j = i then max (f j) d else f j

theorem fine_store (tag fine bank debt : Key → Nat) (now k d : Nat)
    (h : fineSafe tag fine bank debt now) :
    fineSafe tag (raiseAt fine (tag k) d) bank (bankRecord debt k d) now := by
  intro j
  have bound := h j
  simp only [raiseAt, bankRecord]
  by_cases eq : j = k
  · subst j
    simp <;> omega
  · rw [if_neg eq]
    split <;> omega

theorem fine_fallback (tag fine bank debt next : Key → Nat) (now k d : Nat)
    (h : fineSafe tag fine bank debt now) (hit : d ≤ next k)
    (keep : ∀ j, bank j ≤ max now (next j)) :
    fineSafe tag fine next (bankRecord debt k d) now := by
  intro j
  have bound := h j
  have other := keep j
  unfold bankRecord
  split <;> subst_vars <;> omega

theorem fine_expire (tag fine bank debt : Key → Nat) (now slot : Nat)
    (h : fineSafe tag fine bank debt now) (expired : fine slot ≤ now) :
    fineSafe tag (bankRecord fine slot 0) bank debt now := by
  intro j
  have bound := h j
  unfold bankRecord
  split
  · rename_i same
    rw [same] at bound
    omega
  · exact bound

theorem fine_shift (tag fine bank debt : Key → Nat) (now origin : Nat)
    (h : fineSafe tag fine bank debt now) :
    fineSafe tag (fun j => fine j - origin) (fun j => bank j - origin)
      (fun j => debt j - origin) (now - origin) := by
  intro k
  change debt k - origin ≤ max (now - origin) (max (fine (tag k) - origin) (bank k - origin))
  have bound := h k
  omega

theorem fine_grant (tag fine bank debt : Key → Nat) (now k : Nat)
    (h : fineSafe tag fine bank debt now)
    (cold : max (fine (tag k)) (bank k) ≤ now) : debt k ≤ now := by
  have bound := h k
  omega

theorem fine_boundary (whole part now residue scale : Nat)
    (p : part < scale) (r : residue < scale) :
    (whole * scale + part ≤ now * scale + residue) ↔
      (whole < now ∨ (whole = now ∧ part ≤ residue)) := by
  rcases Nat.lt_trichotomy whole now with lt | eq | gt
  · have h := Nat.mul_le_mul_right scale lt
    rw [Nat.succ_mul] at h
    omega
  · subst whole
    omega
  · have h := Nat.mul_le_mul_right scale gt
    rw [Nat.succ_mul] at h
    omega

#print axioms fine_store
#print axioms fine_fallback
#print axioms fine_expire
#print axioms fine_shift
#print axioms fine_grant
#print axioms fine_boundary
end SharedMemory

namespace SharedMemory

/- Entries are (owner-local fingerprint, absolute fixed-point deadline).
   Flattening the nonempty lanes in FIFO order gives the logical queue.
   Every covered key has either expired, an exact fallback bound, or
   at least one witness in the queue. Tags need not be unique. -/
abbrev Q := List (Nat × Nat)
def Covers (q : Q) (tag bank debt : Nat → Nat) (now : Nat) : Prop :=
  ∀ k, debt k ≤ now ∨ debt k ≤ bank k ∨ ∃ d, (tag k, d) ∈ q ∧ debt k ≤ d

theorem append_cover (q : Q) (tag bank debt : Nat → Nat) (n k d : Nat)
    (h : Covers q tag bank debt n) :
    Covers (q ++ [(tag k,d)]) tag bank (bankRecord debt k d) n := by
  intro j
  by_cases e : j = k
  · subst j
    exact Or.inr (Or.inr ⟨d, by simp, by simp [bankRecord]⟩)
  · simp only [bankRecord, if_neg e]
    rcases h j with a | b | ⟨t, ht, le⟩
    · exact Or.inl a
    · exact Or.inr (Or.inl b)
    · exact Or.inr (Or.inr ⟨t, List.mem_append_left _ ht, le⟩)

theorem reclaim_prefix (xs ys : Q) (tag bank debt : Nat → Nat) (n : Nat)
    (h : Covers (xs ++ ys) tag bank debt n)
    (done : ∀ x ∈ xs, x.2 ≤ n) : Covers ys tag bank debt n := by
  intro j
  rcases h j with a | b | ⟨t, ht, le⟩
  · exact Or.inl a
  · exact Or.inr (Or.inl b)
  · rcases List.mem_append.mp ht with old | live
    · exact Or.inl (Nat.le_trans le (done _ old))
    · exact Or.inr (Or.inr ⟨t, live, le⟩)

theorem grant_safe (q : Q) (tag bank debt : Nat → Nat) (n k : Nat)
    (h : Covers q tag bank debt n) (b : bank k ≤ n)
    (cold : ∀ d, (tag k,d) ∈ q → d ≤ n) : debt k ≤ n := by
  rcases h k with a | a | ⟨d, hd, le⟩
  · exact a
  · exact Nat.le_trans a b
  · exact Nat.le_trans le (cold d hd)

theorem fallback (q : Q) (tag bank debt next : Nat → Nat) (n k d : Nat)
    (h : Covers q tag bank debt n) (hit : d ≤ next k)
    (keep : ∀ j, bank j ≤ max n (next j)) :
    Covers q tag next (bankRecord debt k d) n := by
  intro j
  by_cases e : j = k
  · subst j
    exact Or.inr (Or.inl (by simpa [bankRecord] using hit))
  · simp only [bankRecord, if_neg e]
    rcases h j with a | a | a
    · exact Or.inl a
    · have u := keep j
      by_cases l : debt j ≤ n
      · exact Or.inl l
      · exact Or.inr (Or.inl (by omega))
    · exact Or.inr (Or.inr a)

theorem fifo_order (a b interval origin : Nat) (clock : a ≤ b) :
    a + interval - origin ≤ b + interval - origin := by omega

theorem whole_chunk (xs : Q) (last now : Nat)
    (order : ∀ x ∈ xs, x.2 ≤ last) (expired : last ≤ now) :
    ∀ x ∈ xs, x.2 ≤ now := by
  intro x member
  exact Nat.le_trans (order x member) expired

/- All probes are read-only. Owners remain locked until the entire
   transaction is published. Duplicate constraints are coalesced first. -/
def publish (before after : Nat → Nat) (ready : Nat → Prop)
    [Decidable (∀ i, ready i)] : Nat → Nat :=
  if ∀ i, ready i then after else before

theorem reject_atomic (before after : Nat → Nat) (ready : Nat → Prop)
    [Decidable (∀ i, ready i)] (k : Nat) (blocked : ¬ ready k) :
    publish before after ready = before := by
  exact if_neg (fun h => blocked (h k))

theorem commit_atomic (before after : Nat → Nat) (ready : Nat → Prop)
    [Decidable (∀ i, ready i)] (all : ∀ i, ready i) :
    publish before after ready = after := by
  exact if_pos all

/- The 64-bit group stores one link and three nonzero 16-bit tags. -/
theorem unpack (link a b c : Nat) (l : link < 65536) (ha : a < 65536)
    (hb : b < 65536) (hc : c < 65536) :
    let w := link + 65536 * (a + 65536 * (b + 65536 * c))
    w < 18446744073709551616 ∧ w % 65536 = link ∧
    w / 65536 % 65536 = a ∧ w / 4294967296 % 65536 = b ∧
    w / 281474976710656 = c := by
  dsimp
  omega

#print axioms append_cover
#print axioms reclaim_prefix
#print axioms grant_safe
#print axioms fallback
#print axioms fifo_order
#print axioms whole_chunk
#print axioms reject_atomic
#print axioms commit_atomic
#print axioms unpack
end SharedMemory

namespace SharedMemory

/- Exact per-lane equality mask on four unsigned 16-bit fields. A loaded
   tag word is XORed with the replicated query before the mask. -/
theorem four_lanes (a b c d : Nat) (ha : a < 65536) (hb : b < 65536)
    (hc : c < 65536) (hd : d < 65536) :
    let w := a + 65536 * (b + 65536 * (c + 65536 * d))
    w < 18446744073709551616 ∧ w % 65536 = a ∧
      w / 65536 % 65536 = b ∧ w / 4294967296 % 65536 = c ∧
      w / 281474976710656 = d := by
  dsimp
  omega

/- For each XOR lane x, add 0x7fff to low 15 bits. No carry into
   the next lane. The original high bit OR the sum high bit is clear
   exactly when the entire XOR lane vanishes. -/
theorem zero_lane (x : Nat) (h : x < 65536) :
    x % 32768 + 32767 < 65536 ∧
    (x < 32768 ∧ x % 32768 + 32767 < 32768 ↔ x = 0) := by omega

#print axioms zero_lane

theorem lane_eq (a b : BitVec 16) : a ^^^ b = 0 ↔ a = b := by bv_decide

theorem ring_unique (h i j : Nat) (hi : i < 8) (hj : j < 8)
    (same : (h + i) % 8 = (h + j) % 8) : i = j := by omega

theorem address_unique (a b i j : Nat) (hi : i < 16) (hj : j < 16)
    (same : 16 * a + i = 16 * b + j) : a = b ∧ i = j := by omega

theorem directory_bound (n : Nat) (pos : 0 < n) (fits : n ≤ 128) :
    (n - 1) / 16 < 8 ∧ (n - 1) % 16 < 16 ∧
    16 * ((n - 1) / 16) + (n - 1) % 16 + 1 = n := by omega

/- Recycling is prefix deletion followed by append. An older duplicate
   may disappear only after its own expiry. -/
theorem recycle_block (xs ys : Q) (tag bank debt : Nat → Nat) (n k d last : Nat)
    (h : Covers (xs ++ ys) tag bank debt n)
    (order : ∀ x ∈ xs, x.2 ≤ last) (expired : last ≤ n) :
    Covers (ys ++ [(tag k,d)]) tag bank (bankRecord debt k d) n :=
  append_cover ys tag bank debt n k d
    (reclaim_prefix xs ys tag bank debt n h (whole_chunk xs last n order expired))

theorem newest_witness (q : Q) (tag bank debt : Nat → Nat) (n k found : Nat)
    (h : Covers q tag bank debt n)
    (latest : ∀ d, (tag k,d) ∈ q → d ≤ found)
    (test : max (bank k) found ≤ n) : debt k ≤ n := by
  apply grant_safe q tag bank debt n k h (by omega)
  intro d member
  have bound := latest d member
  omega

#print axioms four_lanes
#print axioms lane_eq
#print axioms ring_unique
#print axioms address_unique
#print axioms directory_bound
#print axioms recycle_block
#print axioms newest_witness
end SharedMemory

namespace SharedMemory

/- Owner-relative deadlines. The low 48 bits have 40 whole bits and
   eight fractional bits. Only a residue on the grid is admitted here. -/
theorem compact_exact (tag whole origin frac : Nat)
    (ht : tag < 65536) (lo : origin ≤ whole) (hi : whole - origin < 1099511627776)
    (hf : frac < 256) :
    let w := tag * 281474976710656 + (whole - origin) * 256 + frac
    w < 18446744073709551616 ∧ w / 281474976710656 = tag ∧
    origin + (w % 281474976710656) / 256 = whole ∧
    (w % 256) * 3906250 = frac * 3906250 := by
  dsimp
  omega

theorem aligned_carry (elapsed units part : Nat) :
    (elapsed * (units * 3906250) + part * 3906250) % 1000000000 % 3906250 = 0 := by
  rw [← Nat.mul_assoc, ← Nat.add_mul]
  omega

theorem slide_live (base now stamp : Nat) (mono : base ≤ now)
    (live : now * 256 < base * 256 + stamp) :
    now * 256 + (stamp - (now - base) * 256) = base * 256 + stamp := by omega

theorem slide_expired (base now stamp : Nat) (mono : base ≤ now)
    (old : base * 256 + stamp ≤ now * 256) :
    stamp - (now - base) * 256 = 0 := by omega

/- Rechecking the root after the keyed phase is mandatory. Every
   accepted unit has a unique debit in BOTH budgets. -/
def debitIf (root keyed : Nat) : Nat × Nat :=
  if 0 < root ∧ 0 < keyed then (root - 1, keyed - 1) else (root,keyed)

theorem stage_reject (root keyed : Nat) (blocked : root = 0 ∨ keyed = 0) :
    debitIf root keyed = (root,keyed) := by
  unfold debitIf
  split <;> first | rfl | omega

theorem stage_conserve (root keyed : Nat) (r : 0 < root) (k : 0 < keyed) :
    (debitIf root keyed).1 + 1 = root ∧ (debitIf root keyed).2 + 1 = keyed := by
  simp only [debitIf, if_pos (And.intro r k)]
  omega

/- A pending debit is hidden by exclusive ownership until physical
   publication. An observer cannot distinguish it from an atomic write. -/
def hiddenDebit (physical pending : Nat) := physical - pending

theorem split_publish (physical : Nat) :
    hiddenDebit physical 1 = hiddenDebit (physical - 1) 0 := by
  simp [hiddenDebit]

theorem latest_anchor (localNow rootNow tat cost : Nat) :
    max (max tat localNow) rootNow + cost = max tat (max localNow rootNow) + cost := by
  omega

#print axioms compact_exact
#print axioms aligned_carry
#print axioms slide_live
#print axioms slide_expired
#print axioms stage_reject
#print axioms stage_conserve
#print axioms split_publish
#print axioms latest_anchor
end SharedMemory

namespace SharedMemory

/- Indexed queues store 16 tags in four words. The zero tag is
   reserved for the unoccupied suffix. Deadlines use a separate
   unsigned 32-bit high part and 16-bit low part. -/
theorem indexed_parts (ticks : Nat) (h : ticks < 281474976710656) :
    ticks / 65536 < 4294967296 ∧
    ticks / 65536 * 65536 + ticks % 65536 = ticks := by omega

theorem indexed_tag (t : Nat) (h : t < 65536) :
    0 < (if t = 0 then 1 else t) ∧ (if t = 0 then 1 else t) < 65536 := by
  split <;> omega

theorem indexed_directory (b head block : Nat) (hb : b < 32) :
    32 ≤ 32 + 8 * b + (head + block) % 8 ∧
    32 + 8 * b + (head + block) % 8 < 288 ∧
    (32 + 8 * b + (head + block) % 8 - 32) / 8 = b := by omega

theorem indexed_lane (id i : Nat) (pos : 0 < id) (fit : id ≤ 65535) (lane : i < 16) :
    let slot := 16 * (id - 1) + i
    slot / 4 = 4 * (id - 1) + i / 4 ∧ slot % 4 = i % 4 ∧
    (slot / 4 + 1) * 4 - (3 - slot % 4) = slot + 1 ∧
    slot < 1048560 := by
  dsimp
  omega

/- Reverse traversal can skip only the already inspected
   newer blocks with no matches. The first match in a sorted FIFO
   dominates all older matches, even for remapped tags. -/
theorem indexed_safe (xs ys : Q) (tag bank debt : Nat → Nat) (n k d : Nat)
    (cover : Covers (xs ++ ((tag k,d) :: ys)) tag bank debt n)
    (order : ∀ e ∈ xs, e.2 ≤ d)
    (skip : ∀ e ∈ ys, e.1 ≠ tag k)
    (ready : max (bank k) d ≤ n) : debt k ≤ n := by
  apply newest_witness _ tag bank debt n k d cover _ ready
  intro t mem
  rcases List.mem_append.mp mem with old | newer
  · exact order (tag k,t) old
  · rcases List.mem_cons.mp newer with eq | tail
    · exact Nat.le_of_eq (congrArg Prod.snd eq)
    · exact False.elim (skip (tag k,t) tail rfl)

theorem indexed_atomic (before after : Nat → Nat) (ready : Nat → Prop)
    [Decidable (∀ i, ready i)] :
    (publish before after ready = before ∧ ¬ (∀ i, ready i)) ∨
    (publish before after ready = after ∧ ∀ i, ready i) := by
  unfold publish
  split
  · exact Or.inr ⟨rfl, by assumption⟩
  · exact Or.inl ⟨rfl, by assumption⟩

#print axioms indexed_parts
#print axioms indexed_tag
#print axioms indexed_directory
#print axioms indexed_lane
#print axioms indexed_safe
#print axioms indexed_atomic
end SharedMemory

namespace SharedMemory

/- A private one-permit entry can only reject while live. On a
   miss, expired entries may be reused, otherwise the FIFO or bank
   carries the debit without displacing the live entry. -/
theorem private_live_denies (now due unit : Nat) (live : now < due) :
    now + unit < max now due + unit := by omega

theorem private_or_spill (exact spill debt : Nat → Nat) (now k d : Nat)
    (covered : ∀ i, debt i ≤ max now (max (exact i) (spill i)))
    (exact' spill' : Nat → Nat)
    (preserve : ∀ i, exact i ≤ max now (exact' i) ∧ spill i ≤ max now (spill' i))
    (record : d ≤ exact' k ∨ d ≤ spill' k) :
    ∀ i, bankRecord debt k d i ≤ max now (max (exact' i) (spill' i)) := by
  intro i
  have old := covered i
  have keep := preserve i
  unfold bankRecord
  by_cases e : i = k
  · rw [if_pos e, e]
    omega
  · rw [if_neg e]
    omega

#print axioms private_live_denies
#print axioms private_or_spill
end SharedMemory

namespace SharedMemory

/- Round an off-grid deadline forward. Comparison includes the
   fractional carry even if the rounded residue crosses a whole unit. -/
def roundTick (d : Nat) := (d + 3906249) / 3906250 * 3906250

theorem ceiling_range (d : Nat) :
    d ≤ roundTick d ∧ roundTick d ≤ d + 3906249 := by
  unfold roundTick
  omega

theorem ceiling_carry (whole part : Nat) (h : part < 1000000000) :
    let f := (part + 3906249) / 3906250
    f ≤ 256 ∧
    (whole + f / 256) * 1000000000 + f % 256 * 3906250 =
      roundTick (whole * 1000000000 + part) := by
  dsimp [roundTick]
  omega

theorem ceiling_fifo (a b : Nat) (h : a ≤ b) : roundTick a ≤ roundTick b := by
  unfold roundTick
  omega

theorem ceiling_cover (q : Q) (tag bank debt : Nat → Nat) (n k d : Nat)
    (h : Covers q tag bank debt n) :
    Covers (q ++ [(tag k,roundTick d)]) tag bank (bankRecord debt k d) n := by
  intro j
  by_cases e : j = k
  · subst j
    exact Or.inr (Or.inr ⟨roundTick d, by simp, by simpa [bankRecord] using (ceiling_range d).1⟩)
  · simp only [bankRecord, if_neg e]
    rcases h j with a | b | ⟨t, ht, le⟩
    · exact Or.inl a
    · exact Or.inr (Or.inl b)
    · exact Or.inr (Or.inr ⟨t, List.mem_append_left _ ht, le⟩)

theorem ceiling_boundary (due before after : Nat)
    (early : before < due) (slack : due + 3906249 ≤ after) :
    before < roundTick due ∧ roundTick due ≤ after := by
  have bounds := ceiling_range due
  omega

theorem minute_frontier (start : Nat) :
    start + 60000002400 * 16666666 < roundTick (start + 1000000000000000000) ∧
    roundTick (start + 1000000000000000000) ≤ start + 60000002401 * 16666666 := by
  apply ceiling_boundary <;> omega

#print axioms ceiling_range
#print axioms ceiling_carry
#print axioms ceiling_fifo
#print axioms ceiling_cover
#print axioms ceiling_boundary
#print axioms minute_frontier
end SharedMemory

namespace SharedMemory

/-- Upper bounds count indexed tag words, not reads by the entire transaction. -/
theorem tag_scan_max (n : Nat) (h : n ≤ 128) :
    4 * ((n + 15) / 16) ≤ 32 := by omega

theorem stripe_slots_max (buckets : Nat) (h : buckets ≤ 32) :
    buckets * (8 * 16) ≤ 4096 := by omega

theorem policy_slots_max (stripes live arena : Nat) (h : stripes ≤ 64)
    (per : live ≤ stripes * 4096) (pool : live ≤ arena) :
    live ≤ min arena 262144 := by omega

/-- At each accepted unit the next debt is conservatively represented.
    Rejections do not change the accepted count. -/
inductive History (period : Nat) : Nat → Nat → Prop where
  | empty : History period 0 0
  | charge {accepted due now next : Nat} :
      History period accepted due → due ≤ now → now + period ≤ next →
      History period (accepted + 1) next
  | deny {accepted due : Nat} : History period accepted due →
      History period accepted due

theorem history_bound (period accepted due : Nat)
    (h : History period accepted due) : accepted * period ≤ due := by
  induction h with
  | empty => simp
  | charge _ ready next ih => rw [Nat.succ_mul]; omega
  | deny _ ih => exact ih

theorem through_last_grant (period prior due last : Nat)
    (h : History period prior due) (ready : due ≤ last) :
    prior * period ≤ last := Nat.le_trans (history_bound period prior due h) ready

/-- No extra delay beyond this many nanoseconds for rounding alone.
    Rate is in nano-permits per second and positive. -/
theorem rounding_wait (due rate : Nat) (r : 0 < rate) :
    roundTick due ≤ due + ((3906249 + rate - 1) / rate) * rate := by
  have d := Nat.div_add_mod (3906249 + rate - 1) rate
  have m := Nat.mod_lt (3906249 + rate - 1) r
  have c := ceiling_range due
  rw [Nat.mul_comm rate] at d
  omega

/-- Recovery with one distinct, live, unaliased deadline per eligible
    key, no higher fallback, and enough slack to cover upward rounding. -/
theorem isolated_ready (due bank now : Nat)
    (slack : due + 3906249 ≤ now) (free : bank ≤ now) :
    max bank (roundTick due) ≤ now := by
  have c := ceiling_range due
  omega

/-- Two identities with the same observation are indistinguishable to
    the spill lookup. If one is live, safety rules out admitting the other
    on this observation alone, even if it is free. -/
theorem alias_denial (observe : Nat → Nat) (admit : Nat → Bool)
    (due : Nat → Nat) (a b now : Nat) (same : observe a = observe b)
    (busy : now < due a) (safe : ∀ k, admit (observe k) = true → due k ≤ now) :
    admit (observe b) = false := by
  rw [← same]
  cases h : admit (observe a) with
  | false => rfl
  | true => exact False.elim (Nat.not_le_of_lt busy (safe a h))

#print axioms tag_scan_max
#print axioms stripe_slots_max
#print axioms policy_slots_max
#print axioms history_bound
#print axioms through_last_grant
#print axioms rounding_wait
#print axioms isolated_ready
#print axioms alias_denial
end SharedMemory
