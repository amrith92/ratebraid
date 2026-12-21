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
