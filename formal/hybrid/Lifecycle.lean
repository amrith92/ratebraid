import Std

/- Abstract virtual deadline units: Nat can encode the Java (whole,residue)
   pair exactly. Truth is ghost state; the cold estimate is the minimum
   of all corresponding overflow cells. The proof assumes a static grant,
   distinct targets and the encompassing transaction lock. -/
namespace Lifecycle
abbrev Key := Nat
abbrev Deadline := Nat
def norm (now d : Nat) : Nat := Nat.max now d

structure State where
  now : Nat
  truth : Key → Nat
  exact : Key → Option Nat
  cold : Key → Nat

def authority (s : State) (k : Key) : Deadline :=
  match s.exact k with
  | some d => if s.now < d then d else s.cold k
  | none => s.cold k

def Safe (s : State) : Prop :=
  ∀ k, norm s.now (s.truth k) ≤ norm s.now (authority s k)

def update {α : Type} (f : Key → α) (k : Key) (v : α) : Key → α :=
  fun q => if q = k then v else f q

theorem initial_safe (now : Nat) :
    Safe ⟨now, (fun _ => now), (fun _ => none), (fun _ => now)⟩ := by
  intro k; simp [norm, authority]

/- Since exact authority can expire while an older cold estimate remains,
   prove the change in normalized authority explicitly. -/
theorem advance_safe (s : State) (h : Safe s) (t : Nat) (ht : s.now ≤ t) :
    Safe {s with now := t} := by
  intro k
  have hk := h k
  cases he : s.exact k with
  | none =>
    simp [authority, he, norm] at hk ⊢
    simp only [Nat.max_def] at hk ⊢
    repeat' first | split at hk | split
    all_goals omega
  | some d =>
    by_cases hl : s.now < d
    · by_cases hl' : t < d
      · simp [authority, he, hl, hl', norm] at hk ⊢
        simp only [Nat.max_def] at hk ⊢
        repeat' first | split at hk | split
        all_goals omega
      · simp [authority, he, hl, hl', norm] at hk ⊢
        simp only [Nat.max_def] at hk ⊢
        repeat' first | split at hk | split
        all_goals omega
    · have hl' : ¬ t < d := by omega
      simp [authority, he, hl, hl', norm] at hk ⊢
      simp only [Nat.max_def] at hk ⊢
      repeat' first | split at hk | split
      all_goals omega

/- A fixed-width max publication is conservative: all matching cells are
   raised to at least the victim's deadline. Other keys' estimates may grow
   but never decrease. -/
def estimate {Cell : Type} (rows : List Cell) (cells : Cell → Nat) (upper : Nat) : Nat :=
  match rows with
  | [] => upper
  | c :: tail => Nat.min (cells c) (estimate tail cells upper)

theorem estimate_mono {Cell : Type} (rows : List Cell) (old new : Cell → Nat) (upper : Nat)
    (mono : ∀ c, old c ≤ new c) :
    estimate rows old upper ≤ estimate rows new upper := by
  induction rows with
  | nil => exact Nat.le_refl _
  | cons c rows ih =>
    simp only [estimate]
    have hc := mono c
    simp only [Nat.min_def] at *
    split <;> split <;> omega

theorem estimate_lower {Cell : Type} (rows : List Cell) (cells : Cell → Nat)
    (upper d : Nat) (hu : d ≤ upper) (hc : ∀ c ∈ rows, d ≤ cells c) :
    d ≤ estimate rows cells upper := by
  induction rows with
  | nil => exact hu
  | cons c rows ih =>
    simp only [estimate]
    have hh := hc c (by simp)
    have ht := ih (fun q hq => hc q (by simp [hq]))
    simp only [Nat.min_def]
    split <;> omega

def publish {Cell : Type} [DecidableEq Cell] (cells : Cell → Nat) (victim : List Cell)
    (d : Nat) : Cell → Nat :=
  fun c => if c ∈ victim then Nat.max (cells c) d else cells c

theorem publish_mono {Cell : Type} [DecidableEq Cell] (cells : Cell → Nat)
    (victim query : List Cell) (d upper : Nat) :
    estimate query cells upper ≤ estimate query (publish cells victim d) upper := by
  apply estimate_mono
  intro c
  by_cases hc : c ∈ victim
  · simp [publish, hc, Nat.le_max_left]
  · simp [publish, hc]

theorem publish_victim {Cell : Type} [DecidableEq Cell] (cells : Cell → Nat)
    (victim : List Cell) (d upper : Nat) (hu : d ≤ upper) :
    d ≤ estimate victim (publish cells victim d) upper := by
  apply estimate_lower victim _ upper d hu
  intro c hc
  simp [publish, hc, Nat.le_max_right]

/- Reclaim-only is safe because the exact deadline has already expired;
   the ordinary authority function uses cold for such entries. -/
theorem reclaim_safe (s : State) (h : Safe s) (k : Key)
    (expired : ∀ d, s.exact k = some d → ¬ s.now < d) :
    Safe { s with exact := update s.exact k none } := by
  intro q
  have hq := h q
  by_cases eq : q = k
  · subst q
    cases he : s.exact k with
    | none => simpa [authority, update, he] using hq
    | some d =>
      have hx := expired d he
      simpa [authority, update, he, hx] using hq
  · simpa [authority, update, eq] using hq

/- Live victim migration publishes before deletion. No subtraction of
   shared overflow cells is permitted. -/
theorem spill_safe (s : State) (h : Safe s) (k : Key) (d : Nat)
    (he : s.exact k = some d) (hl : s.now < d)
    (cold' : Key → Nat) (mono : ∀ q, s.cold q ≤ cold' q)
    (published : d ≤ cold' k) :
    Safe {s with exact := update s.exact k none, cold := cold'} := by
  intro q
  have hq := h q
  by_cases eq : q = k
  · subst q
    simp [authority, he, hl, update, norm] at hq ⊢
    simp only [Nat.max_def] at hq ⊢
    repeat' first | split at hq | split
    all_goals omega
  · cases hv : s.exact q with
    | none =>
      have hm := mono q
      simp [authority, hv, update, eq, norm] at hq ⊢
      simp only [Nat.max_def] at hq ⊢
      repeat' first | split at hq | split
      all_goals omega
    | some v =>
      by_cases lv : s.now < v
      · simpa [authority, hv, update, eq, lv] using hq
      · have hm := mono q
        simp [authority, hv, update, eq, lv, norm] at hq ⊢
        simp only [Nat.max_def] at hq ⊢
        repeat' first | split at hq | split
        all_goals omega

/- Promotion does not require a debit. The cold bound is inherited rather
   than erased on promotion; writes to unrelated overflow cells are safe. -/
theorem promote_safe (s : State) (h : Safe s) (k : Key) (d : Nat)
    (hl : s.now < d) (inherit : norm s.now (authority s k) ≤ d) :
    Safe {s with exact := update s.exact k (some d)} := by
  intro q
  have hq := h q
  by_cases eq : q = k
  · subst q
    simp [authority, update, hl, norm] at hq inherit ⊢
    exact Nat.le_trans (Nat.le_trans hq inherit) (Nat.le_max_right _ _)
  · simpa [authority, update, eq] using hq

def next (now tat cost : Nat) : Nat := norm now tat + cost

/- Preparation uses a bound at the common transaction snapshot. A grant
   whose prepared finish fits the configured burst also fits ghost truth.
   A later migration during the same atomic commit does not change truth. -/
theorem prepared_grant_safe (s : State) (h : Safe s) (k : Key)
    (cost cap : Nat)
    (admit : next s.now (authority s k) cost ≤ s.now + cap) :
    next s.now (s.truth k) cost ≤ s.now + cap := by
  have hq := h k
  unfold next at *
  exact Nat.le_trans (Nat.add_le_add_right hq cost) admit

/- A unique target's commit may install the prepared deadline even when
   earlier targets raised its conservative estimate (false collision).
   The true snapshot debt for this key has not changed. -/
theorem commit_exact_safe (s : State) (h : Safe s) (k : Key)
    (cost prepared : Nat) (positive : 0 < cost)
    (bound : next s.now (s.truth k) cost ≤ prepared) :
    Safe {s with truth := update s.truth k (next s.now (s.truth k) cost),
                 exact := update s.exact k (some prepared)} := by
  intro q
  have hq := h q
  by_cases eq : q = k
  · subst q
    have hp : s.now < prepared := by
      simp only [next, norm, Nat.max_def] at bound
      split at bound <;> omega
    simp [authority, update, hp, norm]
    unfold next norm at bound
    simp only [next, norm, Nat.max_def] at bound ⊢
    repeat' first | split at bound | split
    all_goals omega
  · simpa [authority, update, eq] using hq

theorem commit_overflow_safe (s : State) (h : Safe s) (k : Key)
    (cost prepared : Nat) (cold' : Key → Nat)
    (bound : next s.now (s.truth k) cost ≤ prepared)
    (publish : prepared ≤ cold' k) (mono : ∀ q, s.cold q ≤ cold' q) :
    Safe {s with truth := update s.truth k (next s.now (s.truth k) cost),
                 exact := update s.exact k none, cold := cold'} := by
  intro q
  have hq := h q
  by_cases eq : q = k
  · subst q
    simp [authority, update, norm]
    unfold next norm at bound
    simp only [next, norm, Nat.max_def] at bound ⊢
    repeat' first | split at bound | split
    all_goals omega
  · cases he : s.exact q with
    | none =>
      have hm := mono q
      simp [authority, he, update, eq, norm] at hq ⊢
      simp only [Nat.max_def] at hq ⊢
      repeat' first | split at hq | split
      all_goals omega
    | some d =>
      by_cases hl : s.now < d
      · simpa [authority, he, update, eq, hl] using hq
      · have hm := mono q
        simp [authority, he, update, eq, hl, norm] at hq ⊢
        simp only [Nat.max_def] at hq ⊢
        repeat' first | split at hq | split
        all_goals omega

/- Rebase normalization preserves remaining debt. Absolute deadlines can
   be translated after a long refill interval without creating credit. -/
theorem rebase_preserves_debt (now d origin : Nat) (h : origin ≤ now) :
    norm now d - now = norm (now-origin) (d-origin) - (now-origin) := by
  simp only [norm, Nat.max_def]
  split <;> split <;> omega

theorem rebase_bound (now a b origin : Nat) (h : origin ≤ now)
    (hb : norm now a ≤ norm now b) :
    norm (now-origin) (a-origin) ≤ norm (now-origin) (b-origin) := by
  have ha := rebase_preserves_debt now a origin h
  have hc := rebase_preserves_debt now b origin h
  have hl := Nat.le_max_left (now-origin) (a-origin)
  have hr := Nat.le_max_left (now-origin) (b-origin)
  change now-origin ≤ norm (now-origin) (a-origin) at hl
  change now-origin ≤ norm (now-origin) (b-origin) at hr
  omega

theorem rebase_safe (s : State) (h : Safe s) (origin : Nat) (ho : origin ≤ s.now) :
    Safe { now := s.now-origin,
           truth := fun k => s.truth k-origin,
           exact := fun k => (s.exact k).map (fun d => d-origin),
           cold := fun k => s.cold k-origin } := by
  intro k
  have hk := h k
  cases he : s.exact k with
  | none =>
    simp [authority, he] at hk ⊢
    exact rebase_bound s.now (s.truth k) (s.cold k) origin ho hk
  | some d =>
    by_cases hl : s.now < d
    · have hl' : s.now-origin < d-origin := by omega
      simp [authority, he, hl, hl'] at hk ⊢
      exact rebase_bound s.now (s.truth k) d origin ho hk
    · have hl' : ¬ s.now-origin < d-origin := by omega
      simp [authority, he, hl, hl'] at hk ⊢
      exact rebase_bound s.now (s.truth k) (s.cold k) origin ho hk

/- All selected transaction targets must preflight successfully.
   Rejection changes no ghost debt; selected keys are deduplicated. -/
def transaction (truth : Key → Nat) (now cost : Nat) (selected : Key → Bool)
    (accepted : Bool) : Key → Nat :=
  fun k => if accepted && selected k then next now (truth k) cost else truth k

theorem reject_atomic (truth : Key → Nat) (now cost : Nat) (selected : Key → Bool) :
    transaction truth now cost selected false = truth := by
  funext k; simp [transaction]

theorem accept_envelope (s : State) (h : Safe s) (cost : Nat)
    (cap : Key → Nat) (selected : Key → Bool)
    (preflight : ∀ k, selected k = true → next s.now (authority s k) cost ≤ s.now + cap k) :
    ∀ k, selected k = true →
      transaction s.truth s.now cost selected true k ≤ s.now + cap k := by
  intro k hk
  simp [transaction, hk]
  exact prepared_grant_safe s h k cost (cap k) (preflight k hk)

/- One-hop relocation is a representation-only move. Copy a live entry
   into a logically expired alternate address and retire the old address
   under the transaction lock. The complete set of live key/deadline pairs
   is unchanged; no sketch mutation or new credit is needed. -/
abbrev Entry := Key × Deadline

def moveSlot (slots : Nat → Option Entry) (src dst : Nat) : Nat → Option Entry :=
  update (update slots dst (slots src)) src none

theorem relocate_live_iff (slots : Nat → Option Entry) (src dst now : Nat)
    (distinct : src ≠ dst) (expired : ∀ e, slots dst = some e → e.2 ≤ now)
    (entry : Entry) (live : now < entry.2) :
    (∃ i, moveSlot slots src dst i = some entry) ↔
      (∃ i, slots i = some entry) := by
  constructor
  · rintro ⟨i, hi⟩
    by_cases hsrc : i = src
    · subst i; simp [moveSlot, update] at hi
    · by_cases hdst : i = dst
      · subst i
        exact ⟨src, by simpa [moveSlot, update, Ne.symm distinct] using hi⟩
      · exact ⟨i, by simpa [moveSlot, update, hsrc, hdst] using hi⟩
  · rintro ⟨i, hi⟩
    by_cases hsrc : i = src
    · subst i
      exact ⟨dst, by simp [moveSlot, update, Ne.symm distinct, hi]⟩
    · by_cases hdst : i = dst
      · subst i
        have hx := expired entry hi
        exact False.elim ((Nat.not_lt_of_ge hx) live)
      · exact ⟨i, by simp [moveSlot, update, hsrc, hdst, hi]⟩

theorem relocate_placement (slots : Nat → Option Entry) (src dst : Nat)
    (allowed : Nat → Key → Prop)
    (valid : ∀ i e, slots i = some e → allowed i e.1)
    (alternate : ∀ e, slots src = some e → allowed dst e.1) :
    ∀ i e, moveSlot slots src dst i = some e → allowed i e.1 := by
  intro i e he
  by_cases hsrc : i = src
  · subst i; simp [moveSlot, update] at he
  · by_cases hdst : i = dst
    · subst i
      apply alternate e
      simpa [moveSlot, update, hsrc] using he
    · exact valid i e (by simpa [moveSlot, update, hsrc, hdst] using he)

theorem relocate_conserves (before after : State)
    (now : after.now = before.now) (truth : after.truth = before.truth)
    (authorityEq : ∀ k, authority after k = authority before k)
    (h : Safe before) : Safe after := by
  intro k
  rw [now, truth, authorityEq]
  exact h k

/- Within one lock-held transaction, equality of monotone mutation versions
   implies no publication affecting the exact placement has intervened.
   The Java counter is modular; a transaction has far fewer than 2^64 writes. -/
theorem same_version_no_writes (v writes : Nat) (h : v + writes = v) :
    writes = 0 := by omega

end Lifecycle

#print axioms Lifecycle.initial_safe
#print axioms Lifecycle.advance_safe
#print axioms Lifecycle.estimate_mono
#print axioms Lifecycle.estimate_lower
#print axioms Lifecycle.publish_mono
#print axioms Lifecycle.publish_victim
#print axioms Lifecycle.reclaim_safe
#print axioms Lifecycle.spill_safe
#print axioms Lifecycle.promote_safe
#print axioms Lifecycle.prepared_grant_safe
#print axioms Lifecycle.commit_exact_safe
#print axioms Lifecycle.commit_overflow_safe
#print axioms Lifecycle.rebase_preserves_debt
#print axioms Lifecycle.reject_atomic
#print axioms Lifecycle.accept_envelope
#print axioms Lifecycle.rebase_safe
#print axioms Lifecycle.rebase_bound

#print axioms Lifecycle.relocate_live_iff
#print axioms Lifecycle.relocate_placement
#print axioms Lifecycle.relocate_conserves
#print axioms Lifecycle.same_version_no_writes
