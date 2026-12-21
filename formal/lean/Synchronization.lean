import Lean
import SharedMemory

/-!
All-shard work for sequential escrow replays. One event is one offered request,
one cell is one worker × physical budget. Balances and timestamps are the stored
(lazily settled) values. Neither demand nor ownership has to be stationary.
-/

namespace RatebraidFormal
namespace Synchronization

def total {α : Type} (f : α → Nat) (xs : List α) : Nat := (xs.map f).sum

theorem memberLe {α : Type} (f : α → Nat) {a : α} {xs : List α}
    (h : a ∈ xs) : f a ≤ total f xs := by
  induction xs with
  | nil => simp at h
  | cons x xs ih =>
    simp only [total, List.map_cons, List.sum_cons]
    rcases List.mem_cons.mp h with he | ht
    · subst a; omega
    · have hh := ih ht
      unfold total at hh
      omega

/-- Two ghost balances start at zero. The first is cut by withdrawals,
    the second ignores them. Neither gets credit for an incoming transfer. -/
structure Cell where
  credit : Nat
  actual : Nat
  ideal : Nat

abbrev unit : Nat := 1_000_000_000

def Cell.potential (k : Nat) (s : Cell) := min k (s.credit / unit)
def Cell.debt (s : Cell) := if s.actual < s.ideal then 1 else 0

/-- Elapsed time is the change in this cell's last settlement timestamp.
    Rate is nano-permits/second and cap is nano-permits, both pre-event. -/
structure Change where
  pre : Cell
  postCredit : Nat
  elapsed : Nat
  rate : Nat
  cap : Nat
  charged : Bool

def Change.earned (a : Change) := a.elapsed * a.rate / unit
def Change.settle (a : Change) (balance : Nat) := min a.cap (balance + a.earned)
def Change.advance (a : Change) (balance : Nat) := min unit (a.settle balance)
def Change.next (a : Change) : Cell :=
  if a.charged then ⟨a.postCredit, 0, 0⟩ else
    ⟨a.postCredit, min a.postCredit (a.advance a.pre.actual), a.advance a.pre.ideal⟩

def Change.cut (a : Change) :=
  if !a.charged && decide (a.postCredit < a.advance a.pre.actual) then 1 else 0

def Change.cleared (a : Change) := if a.charged then a.pre.debt else 0
def Change.short (a : Change) := a.charged && decide (a.advance a.pre.ideal < unit)
def Change.cold (a : Change) := if a.charged && decide (a.pre.credit < unit) then 1 else 0

def Change.shortfall (k : Nat) (a : Change) :=
  if a.cold = 1 then k - a.next.potential k else 0

def Change.warmDrop (k : Nat) (a : Change) :=
  if a.charged && decide (unit ≤ a.pre.credit) &&
      decide (a.next.potential k < a.pre.potential k) then 1 else 0

def Change.drain (k : Nat) (a : Change) :=
  if a.charged then 0 else a.pre.potential k - a.next.potential k

/-- A charged cell can lose at most one permit relative to its stored balance.
    Peers can lose arbitrary amounts. -/
def Change.valid (a : Change) :=
  a.pre.credit ≤ a.cap ∧ (a.charged → a.pre.credit ≤ a.postCredit + unit)

/-- The integer part of the refill is a conservative lower bound even with
    fractional carry. A real deficit is therefore also a floor-model deficit. -/
theorem deficitWitness (a : Change) (carry : Nat)
    (h : min a.cap (a.pre.credit + (a.elapsed * a.rate + carry) / unit) < unit) :
    a.settle a.pre.credit < unit := by
  unfold Change.settle Change.earned
  unfold unit at *
  omega

theorem nextCredit (a : Change) : a.next.actual ≤ a.next.credit := by
  unfold Change.next
  split <;> simp [Nat.min_le_left]

theorem onePermit (a : Change) (k : Nat) (h : a.valid) (hc : a.charged) :
    a.pre.potential k ≤ a.next.potential k + 1 := by
  have hd := h.2 hc
  simp only [Change.next, hc, ↓reduceIte, Cell.potential]
  unfold unit at *
  omega

theorem cellPotential (a : Change) (k : Nat) (h : a.valid) :
    k * a.cold + a.pre.potential k ≤
      a.warmDrop k + a.shortfall k + a.drain k + a.next.potential k := by
  by_cases hc : a.charged
  · by_cases hl : a.pre.credit < unit
    · have hz : a.pre.potential k = 0 := by
        unfold Cell.potential
        rw [Nat.div_eq_of_lt hl, Nat.min_zero]
      have hm : a.next.potential k ≤ k := Nat.min_le_left _ _
      simp only [Change.warmDrop, Change.shortfall, Change.cold, Change.drain, hc, hl,
        decide_true, Bool.and_self, ↓reduceIte, hz, Nat.mul_one]
      omega
    · have hh := onePermit a k h hc
      simp [Change.warmDrop, Change.shortfall, Change.cold, Change.drain, hc, hl,
        Nat.le_of_not_gt hl]
      split <;> omega
  · simp [Change.warmDrop, Change.shortfall, Change.cold, Change.drain, hc]
    omega

/-- One noncharged withdrawal can introduce at most one unpaid discrepancy.
    The next charge consumes it, even when the charge itself was local. -/
theorem cellDebt (a : Change) :
    a.cleared + a.next.debt ≤ a.pre.debt + a.cut := by
  by_cases hc : a.charged
  · simp [Change.next, Change.cleared, Change.cut, Cell.debt, hc]
  · simp only [Change.next, Change.cleared, Change.cut, Cell.debt, hc, ↓reduceIte]
    simp
    unfold Change.advance Change.settle
    split <;> split <;> split <;> omega

inductive Outcome where
  | fast | slow | localDeny | globalDeny
  deriving DecidableEq

structure Event where
  cells : List Change
  outcome : Outcome

def Event.valid (e : Event) :=
  (∀ a ∈ e.cells, a.valid) ∧
  (e.outcome = .slow → ∃ a ∈ e.cells, a.charged ∧ a.settle a.pre.credit < unit)

def Event.before (e : Event) := e.cells.map Change.pre
def Event.after (e : Event) := e.cells.map Change.next
def Event.global (e : Event) := if e.outcome = .slow then 1 else 0
def Event.uncached (e : Event) := if e.outcome = .globalDeny then 1 else 0
def Event.admitted (e : Event) := if e.outcome = .fast ∨ e.outcome = .slow then 1 else 0
def Event.short (e : Event) := if e.cells.any Change.short then 1 else 0

theorem coldWitness (e : Event) (h : e.valid) :
    e.global ≤ total Change.cold e.cells := by
  unfold Event.global
  split
  · next hs =>
      obtain ⟨a, ha, hc, hm⟩ := h.2 hs
      have hcap := (h.1 a ha).1
      unfold Change.settle at hm
      have hl : a.pre.credit < unit := by omega
      exact Nat.le_trans (by simp [Change.cold, hc, hl]) (memberLe Change.cold ha)
  · omega

theorem demandWitness (e : Event) (h : e.valid)
    (inv : ∀ s ∈ e.before, s.actual ≤ s.credit) :
    e.global ≤ e.short + total Change.cleared e.cells := by
  unfold Event.global
  split
  · next hs =>
      obtain ⟨a, ha, hc, hm⟩ := h.2 hs
      by_cases hy : a.advance a.pre.ideal < unit
      · have hex : e.cells.any Change.short = true :=
          List.any_eq_true.mpr ⟨a, ha, by simp [Change.short, hc, hy]⟩
        simp [Event.short, hex]
      · have hl := inv a.pre (List.mem_map.mpr ⟨a, ha, rfl⟩)
        unfold Change.advance Change.settle at hy
        unfold Change.settle at hm
        have hd : a.pre.actual < a.pre.ideal := by omega
        have he : a.cleared = 1 := by simp [Change.cleared, hc, Cell.debt, hd]
        have hh := memberLe Change.cleared ha
        omega
  · omega

def potential (k : Nat) := total (Cell.potential k)
def debt := total Cell.debt

def Event.cost (k : Nat) (e : Event) :=
  total (Change.warmDrop k) e.cells + total (Change.shortfall k) e.cells +
    total (Change.drain k) e.cells

def Event.cuts (e : Event) := total Change.cut e.cells

theorem groupPotential (k : Nat) (xs : List Change) (h : ∀ a ∈ xs, a.valid) :
    k * total Change.cold xs + potential k (xs.map Change.pre) ≤
      total (Change.warmDrop k) xs + total (Change.shortfall k) xs +
      total (Change.drain k) xs + potential k (xs.map Change.next) := by
  induction xs with
  | nil => simp [potential, total]
  | cons a xs ih =>
    have hs := cellPotential a k (h a (by simp))
    have ht := ih (fun b hb => h b (by simp [hb]))
    simp only [potential, total, List.map_cons, List.sum_cons, Nat.mul_add] at ht ⊢
    omega

theorem groupDebt (xs : List Change) :
    total Change.cleared xs + debt (xs.map Change.next) ≤
      debt (xs.map Change.pre) + total Change.cut xs := by
  induction xs with
  | nil => simp [debt, total]
  | cons a xs ih =>
    have hs := cellDebt a
    simp only [debt, total, List.map_cons, List.sum_cons] at ih ⊢
    omega

theorem eventPotential (k : Nat) (e : Event) (h : e.valid) :
    k * e.global + potential k e.before ≤ e.cost k + potential k e.after := by
  have hm := Nat.mul_le_mul_left k (coldWitness e h)
  have hp := groupPotential k e.cells h.1
  unfold Event.cost Event.before Event.after
  omega

theorem eventDebt (e : Event) (h : e.valid)
    (inv : ∀ s ∈ e.before, s.actual ≤ s.credit) :
    e.global + debt e.after ≤ e.short + e.cuts + debt e.before := by
  have hm := demandWitness e h inv
  have hd := groupDebt e.cells
  unfold Event.before Event.after Event.cuts
  omega

/-- Chaining the actual stored balances and both ghost balances across offers
    prevents arbitrary resetting between measurements. -/
inductive Replay : List Cell → List Event → List Cell → Prop
  | empty (s : List Cell) : Replay s [] s
  | more {e : Event} {es : List Event} {t : List Cell} :
      e.valid → Replay e.after es t → Replay e.before (e :: es) t

theorem replayPotential (k : Nat) {s t : List Cell} {es : List Event}
    (hr : Replay s es t) :
    k * total Event.global es + potential k s ≤ total (Event.cost k) es + potential k t := by
  induction hr with
  | empty s => simp [total]
  | @more e es t he _ ih =>
    have hs := eventPotential k e he
    simp only [total, List.map_cons, List.sum_cons, Nat.mul_add] at ih ⊢
    omega

theorem replayDemand {s t : List Cell} {es : List Event} (hr : Replay s es t)
    (inv : ∀ a ∈ s, a.actual ≤ a.credit) :
    total Event.global es + debt t ≤ total Event.short es + total Event.cuts es + debt s := by
  induction hr with
  | empty s => simp [total]
  | @more e es t he _ ih =>
    have hs := eventDebt e he inv
    have ht := ih (by
      intro a ha
      obtain ⟨b, _, rfl⟩ := List.mem_map.mp ha
      exact nextCredit b)
    simp only [total, List.map_cons, List.sum_cons] at ht ⊢
    omega

theorem admittedBound (es : List Event) :
    total Event.global es ≤ total Event.admitted es := by
  induction es with
  | nil => simp [total]
  | cons e es ih =>
    have hh : e.global ≤ e.admitted := by
      cases hx : e.outcome <;> simp [Event.global, Event.admitted, hx]
    simp only [total, List.map_cons, List.sum_cons] at ih ⊢
    omega

def successBound (k : Nat) (s : List Cell) (es : List Event) (t : List Cell) :=
  min (total Event.admitted es) (min (total Event.short es + total Event.cuts es + debt s)
    ((total (Event.cost k) es + potential k t - potential k s) / k))

theorem successfulGlobalBound (k : Nat) (hk : 0 < k) {s t : List Cell} {es : List Event}
    (hr : Replay s es t) (inv : ∀ a ∈ s, a.actual ≤ a.credit) :
    total Event.global es ≤ successBound k s es t := by
  have ha := admittedBound es
  have hd := replayDemand hr inv
  have hp := replayPotential k hr
  have hb : total Event.global es ≤ (total (Event.cost k) es + potential k t -
      potential k s) / k := by
    rw [Nat.le_div_iff_mul_le hk, Nat.mul_comm]
    omega
  unfold successBound
  omega

/-- The local worker lock is taken once on every offer. Only the slow and
    globally denied outcomes require an additional all-worker pass. -/
def Event.locks (workers : Nat) (e : Event) : Nat :=
  match e.outcome with
  | .fast | .localDeny => 1
  | .slow | .globalDeny => 1 + workers

theorem lockAccounting (workers : Nat) (es : List Event) :
    total (Event.locks workers) es =
      es.length + workers * (total Event.global es + total Event.uncached es) := by
  induction es with
  | nil => simp [total]
  | cons e es ih =>
    have hh : e.locks workers = 1 + workers * (e.global + e.uncached) := by
      cases hx : e.outcome <;> simp [Event.locks, Event.global, Event.uncached, hx]
    simp only [total, List.map_cons, List.sum_cons, List.length_cons, Nat.mul_add] at ih hh ⊢
    omega

theorem synchronizationBound (workers k : Nat) (hk : 0 < k)
    {s t : List Cell} {es : List Event} (hr : Replay s es t)
    (inv : ∀ a ∈ s, a.actual ≤ a.credit) :
    total (Event.locks workers) es ≤
      es.length + workers * (successBound k s es t + total Event.uncached es) := by
  rw [lockAccounting]
  exact Nat.add_le_add_left
    (Nat.mul_le_mul_left workers
      (Nat.add_le_add_right (successfulGlobalBound k hk hr inv) _)) _

/-- A second, workload-independent budget for changes of ownership.
    One step per committed debit of a particular budget. The state is the
    sum of capped observations across its workers. A proportional reset is
    counted even if it recomputes the same allocation. An exchange consumes
    past observations before counting this admission. -/
inductive Epochs (n b : Nat) : Nat → Nat → Nat → Nat → Prop
  | start : Epochs n b 0 0 0 0
  | sample {a x r s t} : Epochs n b a x r s → t ≤ s + 1 → Epochs n b (a+1) x r t
  | exchange {a x r s} : Epochs n b a x r s → n ≤ s → Epochs n b (a+1) (x+1) r 1
  | reset {a x r s} : Epochs n b a x r s → b ≤ s + 1 → Epochs n b (a+1) x (r+1) 0

theorem observationBudget {n b a x r s : Nat} (h : Epochs n b a x r s) :
    n * x + b * r + s ≤ a := by
  induction h with
  | start => simp
  | sample _ _ ih => omega
  | exchange _ _ ih => rw [Nat.mul_add, Nat.mul_one]; omega
  | reset _ _ ih => rw [Nat.mul_add, Nat.mul_one]; omega

theorem ownershipBound {n b a x r s : Nat} (h : Epochs n b a x r s)
    (hn : 0 < n) (hb : n ≤ b) :
    x + r ≤ a / n := by
  have h1 := observationBudget h
  have h2 := Nat.mul_le_mul_right r hb
  rw [Nat.le_div_iff_mul_le hn, Nat.mul_comm, Nat.mul_add]
  omega

/-- Safe fallback for an arbitrary single-driver request stream, even
    without a deficit witness. Includes local and globally denied offers. -/
theorem worstCaseLocks (workers : Nat) (es : List Event) :
    total (Event.locks workers) es ≤ es.length * (1 + workers) := by
  induction es with
  | nil => simp [total]
  | cons e es ih =>
    have hh : e.locks workers ≤ 1 + workers := by
      cases hx : e.outcome <;> simp [Event.locks, hx]
    simp only [total, List.map_cons, List.sum_cons, List.length_cons, Nat.add_mul, Nat.one_mul] at ih ⊢
    omega

/-- The all-slow case attains the worst case even with no ownership changes.
    Java exercises this with a sub-permit cap per worker and a stationary stream. -/
theorem tightLocks (workers : Nat) (es : List Event)
    (slow : ∀ e ∈ es, e.outcome = .slow) :
    total (Event.locks workers) es = es.length * (1 + workers) := by
  induction es with
  | nil => simp [total]
  | cons e es ih =>
    have hh := slow e (by simp)
    have ht := ih (fun x hx => slow x (by simp [hx]))
    simp only [total, List.map_cons, List.sum_cons, List.length_cons, Nat.add_mul, Nat.one_mul] at ht ⊢
    rw [ht]
    simp [Event.locks, hh, Nat.add_comm]

/- A slot's exclusive bit is the announcement. A racing claimant may hold
   that bit after a writer has scanned past it, but may not enter the ledger.
   Model one arbitrary slot, projecting away other slots and inert waits. -/
inductive SlotPhase where
  | idle | published | inside
  deriving DecidableEq

inductive Reachable : Bool → Bool → SlotPhase → Prop where
  | start : Reachable false false .idle
  | publish {c seen} : Reachable c seen .idle → Reachable c seen .published
  | enter {seen} : Reachable false seen .published → Reachable false seen .inside
  | backOut {seen} : Reachable true seen .published → Reachable true seen .idle
  | leave {c seen} : Reachable c seen .inside → Reachable c seen .idle
  | close {p} : Reachable false false p → Reachable true false p
  | scan : Reachable true false .idle → Reachable true true .idle
  | reopen {p} : Reachable true true p → Reachable false false p

theorem scannedExcludesLocal {c seen : Bool} {p : SlotPhase} (h : Reachable c seen p) :
    seen = true → c = true ∧ p ≠ .inside := by
  induction h with
  | enter _ ih => intro e; exact Bool.noConfusion (ih e).1
  | publish _ ih => intro e; exact ⟨(ih e).1, by decide⟩
  | leave _ ih => intro e; exact ⟨(ih e).1, by decide⟩
  | _ => simp

/-- A completed scan covers the whole pool, even if a previously scanned
    slot has a new tentative claimant. -/
theorem writerExclusion {n : Nat} {phase : Fin n → SlotPhase}
    (drained : ∀ i, Reachable true true (phase i)) :
    ∀ i, phase i ≠ .inside := fun i => (scannedExcludesLocal (drained i) rfl).2

/-- The sequential donor loop, in cyclic order starting after the borrower. -/
def withdraw : List Nat → Nat → List Nat
  | [], _ => []
  | d :: ds, need => (d - min d need) :: withdraw ds (need - min d need)

theorem withdrawTotal (peers : List Nat) (need : Nat) :
    (withdraw peers need).sum = peers.sum - need := by
  induction peers generalizing need with
  | nil => simp [withdraw]
  | cons d ds ih => simp only [withdraw, List.sum_cons, ih]; omega

/-- Under exclusive access prepare observes all settled credit. After paying
    the shortfall, reclaim moves at most the remaining peer credit. -/
theorem gatedDebit (peers : List Nat) (localCredit wanted : Nat)
    (prepared : unit ≤ localCredit + peers.sum) :
    let due := unit - min unit localCredit
    let rest := withdraw peers due
    let moved := min wanted rest.sum
    (localCredit - min unit localCredit + moved) + (withdraw rest wanted).sum + unit =
        localCredit + peers.sum := by
  dsimp only
  simp only [withdrawTotal]
  omega

/-- A single-driver gated global pass has one writer acquisition, and
    still needs n slot probes. Unsuccessful global passes are included. -/
theorem gatedWork (n k : Nat) (hk : 0 < k) {s t : List Cell} {es : List Event}
    (hr : Replay s es t) (inv : ∀ a ∈ s, a.actual ≤ a.credit) :
    let passes := total Event.global es + total Event.uncached es
    let bound := successBound k s es t + total Event.uncached es
    total (Event.locks 1) es ≤ es.length + bound ∧ n * passes ≤ n * bound ∧
      total (Event.locks n) es + passes = total (Event.locks 1) es + n * passes := by
  refine ⟨?_, Nat.mul_le_mul_left n (Nat.add_le_add_right (successfulGlobalBound k hk hr inv) _), ?_⟩
  · simpa using synchronizationBound 1 k hk hr inv
  · rw [lockAccounting, lockAccounting, Nat.one_mul]
    omega

/- Incremental reclaim, projected onto a single budget. All arithmetic
   below is in nano-permits. Local spending and bounded refill can occur
   between visits. A loan takes equal credit and burst headroom. -/
theorem takeLoan (x c a : Nat) (fits : x ≤ c) (funded : a ≤ x) :
    x - a ≤ c - a ∧ x - a + a = x ∧ c - a + a = c := by omega

theorem refundLoan (free held cap : Nat) (fits : free ≤ cap) :
    free + held ≤ cap + held ∧ free + held - held = free := by omega

inductive LoanRun : Nat → Nat → Nat → Nat → Nat → Nat → Nat → Prop where
  | start {x c} : x ≤ c → LoanRun x c x c 0 0 0
  | reserve {x c f k h e s a} : LoanRun x c f k h e s → a ≤ f →
      LoanRun x c (f-a) (k-a) (h+a) e s
  | spend {x c f k h e s a} : LoanRun x c f k h e s → a ≤ f →
      LoanRun x c (f-a) k h e (s+a)
  | earn {x c f k h e s a} : LoanRun x c f k h e s → f+a ≤ k →
      LoanRun x c (f+a) k h (e+a) s
  | refund {x c f k h e s a} : LoanRun x c f k h e s → a ≤ h →
      LoanRun x c (f+a) (k+a) (h-a) e s

/-- Aggregate of arbitrary donors at any visit boundary. Earned counts
    only refill actually accepted under the reduced caps. -/
theorem loanInvariant {x c f k h e s : Nat} (r : LoanRun x c f k h e s) :
    f ≤ k ∧ k + h = c ∧ f + h + s = x + e := by
  induction r <;> omega

theorem abortLoans {x c f k h e s : Nat} (r : LoanRun x c f k h e s) :
    f + h ≤ c ∧ f + h + s = x + e := by
  have := loanInvariant r
  omega

/-- All affected budgets must prepare first. For each committed budget,
    the borrower keeps only the funded remainder after one debit. -/
theorem commitLoans {x c f k h e s y cap : Nat} (r : LoanRun x c f k h e s)
    (short : y < unit) (ready : unit ≤ y + h)
    (limited : h ≤ unit - y + min (16 * unit) cap) :
    let moved := h - (unit - y)
    moved ≤ cap ∧ moved ≤ 16 * unit ∧ f ≤ c ∧
      f + moved + s + unit = x + e + y := by
  have := loanInvariant r
  dsimp only
  omega

/-- Every partial first pass stays below the old grant. Every partial
    second pass stays below the new grant. Applies to rate and cap. -/
theorem stagedShares (old fresh : List Nat) (start finish : Nat)
    (ho : old.sum = start) (hn : fresh.sum = finish)
    (step : List Nat) (first : ∀ i : Nat, step[i]? = none ↔ old[i]? = none)
    (next : ∀ i : Nat, step[i]? = none ↔ fresh[i]? = none)
    (phase : (∀ i : Nat, step[i]?.getD 0 ≤ old[i]?.getD 0) ∨
             (∀ i : Nat, step[i]?.getD 0 ≤ fresh[i]?.getD 0)) :
    step.sum ≤ max start finish := by
  have mono : ∀ a b : List Nat, (∀ i : Nat, a[i]? = none ↔ b[i]? = none) →
      (∀ i : Nat, a[i]?.getD 0 ≤ b[i]?.getD 0) → a.sum ≤ b.sum := by
    intro a
    induction a with
    | nil => intros; simp
    | cons x xs ih =>
      intro b eq le
      cases b with
      | nil => have := eq 0; simp at this
      | cons y ys =>
        have head : x ≤ y := by simpa using le 0
        exact Nat.add_le_add head (ih ys (fun i => by simpa using eq (i+1))
          (fun i => by simpa using le (i+1)))
  rcases phase with h | h
  · have := mono step old first h; omega
  · have := mono step fresh next h; omega

/-- One borrower visit and at most three traversals per short budget:
    reserve plus sample suffix, decrease, increase. Aborts use at most two.
    Each entry of rows is the list of peer visits per budget in a pass. -/
theorem incrementalVisits (rows : List (List Nat)) (n width : Nat)
    (work : ∀ row ∈ rows, row.length ≤ width ∧ ∀ v ∈ row, v ≤ 3 * (n-1)) :
    total (fun row => 1 + row.sum) rows ≤ rows.length * (1 + width * (3 * (n-1))) := by
  have per : ∀ row : List Nat, (∀ v ∈ row, v ≤ 3 * (n-1)) →
      row.sum ≤ row.length * (3 * (n-1)) := by
    intro row
    induction row with
    | nil => simp
    | cons x xs ih =>
      intro h
      have hx := h x (by simp)
      have hs := ih (fun v hv => h v (by simp [hv]))
      simp only [List.sum_cons, List.length_cons, Nat.add_mul, Nat.one_mul]
      omega
  induction rows with
  | nil => simp [total]
  | cons row rs ih =>
    have h := work row (by simp)
    have hx := Nat.le_trans (per row h.2) (Nat.mul_le_mul_right _ h.1)
    have hs := ih (fun a ha => work a (by simp [ha]))
    simp only [total, List.map_cons, List.sum_cons, List.length_cons, Nat.add_mul, Nat.one_mul] at hs ⊢
    omega

#print axioms takeLoan
#print axioms refundLoan
#print axioms loanInvariant
#print axioms abortLoans
#print axioms commitLoans
#print axioms stagedShares
#print axioms incrementalVisits

#print axioms scannedExcludesLocal
#print axioms writerExclusion
#print axioms withdrawTotal
#print axioms gatedDebit
#print axioms gatedWork

#print axioms tightLocks
#print axioms memberLe
#print axioms deficitWitness
#print axioms nextCredit
#print axioms onePermit
#print axioms cellPotential
#print axioms cellDebt
#print axioms coldWitness
#print axioms demandWitness
#print axioms groupPotential
#print axioms groupDebt
#print axioms eventPotential
#print axioms eventDebt
#print axioms replayPotential
#print axioms replayDemand
#print axioms admittedBound
#print axioms successfulGlobalBound
#print axioms lockAccounting
#print axioms synchronizationBound
#print axioms observationBudget
#print axioms ownershipBound
#print axioms worstCaseLocks

/-!
A fixed worker owns fixed burst and refill rights until a coordination event.
Budgets are checked separately. One event can repair every budget at once.
All quantities below are natural numbers after clearing rational denominators.
-/

inductive SilentRun (c r : Nat) : Nat → Nat → Nat → Prop where
  | init {x} (funded : x ≤ c) : SilentRun c r 0 x 0
  | serve {t x s dt cost} (h : SilentRun c r t x s)
      (ok : cost ≤ min c (x + dt * r)) :
      SilentRun c r (t + dt) (min c (x + dt * r) - cost) (s + cost)

theorem silentRunBound {c r t x s : Nat} (h : SilentRun c r t x s) :
    x + s ≤ c + t * r := by
  induction h with
  | init h => simp [h]
  | serve h ok ih => rw [Nat.add_mul]; omega

/-- Durations can differ between workers. The two observed charges
    interpolate to one common duration. A dropped request can be present
    in both intervals. Convex weights charge it at most once. -/
structure WindowPair where
  a : Nat
  b : Nat
  t : Nat
  u : Nat
  x : Nat
  y : Nat

def WindowPair.value (p : WindowPair) := p.a * p.x + p.b * p.y

def WindowPair.valid (p : WindowPair) (den d : Nat) : Prop :=
  p.a + p.b = den ∧ p.a * p.t + p.b * p.u ≤ den * d

structure PrivateRights where
  cap : Nat
  rate : Nat
  missed : Nat

def Covers (s : PrivateRights) (time demand unit : Nat) : Prop :=
  ∃ x paid, SilentRun s.cap s.rate time x paid ∧ demand ≤ paid + s.missed * unit

theorem singleCover {s : PrivateRights} {t x v : Nat} (h : Covers s t x v) :
    x ≤ s.cap + t * s.rate + s.missed * v := by
  obtain ⟨_, _, run, _⟩ := h
  have := silentRunBound run
  omega

theorem pairCover {p : WindowPair} {s : PrivateRights} {den d v : Nat}
    (ok : p.valid den d) (l : Covers s p.t p.x v) (r : Covers s p.u p.y v) :
    p.value ≤ den * (s.cap + d * s.rate + s.missed * v) := by
  obtain ⟨weight, span⟩ := ok
  calc
    _ ≤ p.a * (s.cap + p.t * s.rate + s.missed * v) +
        p.b * (s.cap + p.u * s.rate + s.missed * v) :=
          Nat.add_le_add (Nat.mul_le_mul_left _ (singleCover l))
            (Nat.mul_le_mul_left _ (singleCover r))
    _ = (p.a + p.b) * s.cap + (p.a * p.t + p.b * p.u) * s.rate +
        (p.a + p.b) * (s.missed * v) := by
          simp only [Nat.mul_add, Nat.add_mul, Nat.mul_assoc]
          omega
    _ ≤ den * s.cap + den * d * s.rate + den * (s.missed * v) := by
          rw [weight]
          exact Nat.add_le_add (Nat.add_le_add (Nat.le_refl _) (Nat.mul_le_mul_right _ span)) (Nat.le_refl _)
    _ = _ := by simp only [Nat.mul_add, Nat.mul_assoc]

/-- One pair per worker. The loss is the number of distinct omitted
    charges on that worker throughout the block, not per window. -/
inductive Partition (den d v : Nat) :
    List WindowPair → Nat → Nat → Nat → Prop where
  | nil : Partition den d v [] 0 0 0
  | cons {ps c r l} (p : WindowPair) (s : PrivateRights)
      (ok : p.valid den d)
      (ha : Covers s p.t p.x v) (hb : Covers s p.u p.y v)
      (tail : Partition den d v ps c r l) :
      Partition den d v (p :: ps) (s.cap+c) (s.rate+r) (s.missed+l)

theorem partitionCover {ps : List WindowPair} {den d v c r l : Nat}
    (h : Partition den d v ps c r l) :
    total WindowPair.value ps ≤ den * (c + d * r + l * v) := by
  induction h with
  | nil => simp [total]
  | cons p s ok ha hb _ ih =>
    have sum := Nat.add_le_add (pairCover ok ha hb) ih
    simp only [total, List.map_cons, List.sum_cons] at sum ⊢
    rw [← Nat.mul_add] at sum
    apply Nat.le_trans sum
    apply Nat.mul_le_mul_left
    rw [Nat.mul_add, Nat.add_mul]
    omega

/-- A successful test certifies either one coordination or at least
    k omitted legitimate requests. Its budget can vary from block to block. -/
structure Difficult (k : Nat) where
  pairs : List WindowPair
  den : Nat
  width : Nat
  unit : Nat
  cap : Nat
  rate : Nat
  events : Nat
  missed : Nat
  deficit : den * (cap + width * rate + (k-1) * unit) < total WindowPair.value pairs
  silent : events = 0 → ∃ c r l, c ≤ cap ∧ r ≤ rate ∧ l ≤ missed ∧
    Partition den width unit pairs c r l

theorem lossOrCoordination {k : Nat} (b : Difficult k) :
    k ≤ b.events * k + b.missed := by
  by_cases e : b.events = 0
  · obtain ⟨c,r,l,hc,hr,hl,h⟩ := b.silent e
    by_cases enough : k ≤ b.missed
    · omega
    have small : l ≤ k-1 := by omega
    have cover := partitionCover h
    have bound := Nat.mul_le_mul_left b.den (Nat.add_le_add
      (Nat.add_le_add hc (Nat.mul_le_mul_left b.width hr)) (Nat.mul_le_mul_right b.unit small))
    exact False.elim (Nat.not_lt_of_ge (Nat.le_trans cover bound) b.deficit)
  · have pos : 1 ≤ b.events := by omega
    have hh := Nat.mul_le_mul_right k pos
    rw [Nat.one_mul] at hh
    omega

theorem packingCost {k : Nat} (blocks : List (Difficult k)) :
    blocks.length * k ≤ total Difficult.events blocks * k + total Difficult.missed blocks := by
  induction blocks with
  | nil => simp [total]
  | cons b bs ih =>
    have h := lossOrCoordination b
    simp only [total, List.map_cons, List.sum_cons, List.length_cons] at ih ⊢
    rw [Nat.add_mul, Nat.add_mul, Nat.one_mul]
    omega

/-- Prefixes outside the witness intervals may already have forced losses
    because the aggregate starts empty. Use any independently proved floor. -/
theorem emptyPrefix {offers served credit rate time unit : Nat} (hu : 0 < unit)
    (limited : served * unit + credit ≤ time * rate) :
    offers - time * rate / unit ≤ offers - served := by
  have h := (Nat.le_div_iff_mul_le hu).mpr (show served * unit ≤ time * rate by omega)
  omega

theorem goodputFloor {k : Nat} (hk : 0 < k) (bs : List (Difficult k))
    {events allowable forced : Nat}
    (disjointEvents : total Difficult.events bs ≤ events)
    (disjointLoss : total Difficult.missed bs + forced ≤ allowable) :
    bs.length - (allowable - forced) / k ≤ events := by
  have h := packingCost bs
  have step := Nat.mul_le_mul_right k disjointEvents
  have hf : (bs.length - events) * k ≤ allowable - forced := by
    rw [Nat.sub_mul]
    omega
  have hq := (Nat.le_div_iff_mul_le hk).mpr hf
  omega

theorem fixedFloor (bs : List (Difficult 1)) {events : Nat}
    (distinct : total Difficult.events bs ≤ events)
    (kept : total Difficult.missed bs = 0) : bs.length ≤ events := by
  have h := packingCost bs
  simp only [Nat.mul_one, kept, Nat.add_zero] at h
  exact Nat.le_trans h distinct

/-- Aggregated accounting for the constructive schedule. A paid event
    pools balances, charges all applicable budgets and may discard surplus.
    Silent admissions and the pooled debit are counted in paid. -/
inductive Carried (rate : Nat) : Nat → Nat → Nat → Prop where
  | empty : Carried rate 0 0 0
  | epoch {t x s dt init localPaid pooled finish}
      (prev : Carried rate t x s) (transfer : pooled + init ≤ x)
      (localBound : localPaid + finish ≤ init + dt * rate) :
      Carried rate (t + dt) finish (s + pooled + localPaid)

theorem carriedConservation {rate t x s : Nat} (h : Carried rate t x s) :
    x + s ≤ t * rate := by
  induction h with
  | empty => simp
  | epoch prev transfer localBound ih => rw [Nat.add_mul]; omega

#print axioms silentRunBound
#print axioms singleCover
#print axioms pairCover
#print axioms partitionCover
#print axioms lossOrCoordination
#print axioms packingCost
#print axioms emptyPrefix
#print axioms goodputFloor
#print axioms fixedFloor
#print axioms carriedConservation


/-- A common horizon T prices one prefix chosen independently for
    each worker. A weight alpha/den at most min(1,T/t) covers demand
    at time t. The t=0 case uses weight one. -/
theorem pricedPrefix {alpha den t T r demand loss unit : Nat}
    (weight : alpha ≤ den) (span : alpha * t ≤ den * T)
    (empty : demand ≤ t * r + loss * unit) :
    alpha * demand ≤ den * (T * r + loss * unit) := by
  apply Nat.le_trans (Nat.mul_le_mul_left alpha empty)
  rw [Nat.mul_add, Nat.mul_add, ← Nat.mul_assoc alpha t, ← Nat.mul_assoc den T]
  exact Nat.add_le_add (Nat.mul_le_mul_right _ span) (Nat.mul_le_mul_right _ weight)

structure StartTerm where
  price : Nat
  servedRate : Nat
  dropped : Nat

theorem startSum {den T unit : Nat} {xs : List StartTerm}
    (h : ∀ x ∈ xs, x.price ≤ den * (T * x.servedRate + x.dropped * unit)) :
    total StartTerm.price xs ≤ den * (T * total StartTerm.servedRate xs +
      total StartTerm.dropped xs * unit) := by
  induction xs with
  | nil => simp [total]
  | cons x xs ih =>
    have tail := ih (fun y hy => h y (List.mem_cons_of_mem x hy))
    have hj := Nat.add_le_add (h x (by simp)) tail
    simp only [total, List.map_cons, List.sum_cons] at hj ⊢
    rw [← Nat.mul_add] at hj
    apply Nat.le_trans hj
    apply Nat.mul_le_mul_left
    rw [Nat.mul_add, Nat.add_mul]
    omega

theorem forcedStartLoss {den T unit rate k : Nat} {xs : List StartTerm}
    (h : ∀ x ∈ xs, x.price ≤ den * (T * x.servedRate + x.dropped * unit))
    (rights : total StartTerm.servedRate xs ≤ rate)
    (pressure : den * (T * rate + (k-1) * unit) < total StartTerm.price xs) :
    k ≤ total StartTerm.dropped xs := by
  by_cases high : k ≤ total StartTerm.dropped xs
  · exact high
  · have low : total StartTerm.dropped xs ≤ k-1 := by omega
    have b := Nat.mul_le_mul_left den (Nat.add_le_add (Nat.mul_le_mul_left T rights)
      (Nat.mul_le_mul_right unit low))
    exact False.elim (Nat.not_lt_of_ge (Nat.le_trans (startSum h) b) pressure)

/-- The prefix and suffix have disjoint request indices. If the prefix
    coordinates it costs one event. Otherwise it pays the stronger loss H.
    The silent branch is impossible when H exceeds the rejection allowance. -/
theorem prefixPacking {k : Nat} (hk : 0 < k) (bs : List (Difficult k))
    {events L F H prefixLoss prefixEvents : Nat}
    (eventCover : prefixEvents + total Difficult.events bs ≤ events)
    (lossCover : prefixLoss + total Difficult.missed bs ≤ L)
    (always : F ≤ prefixLoss) (silent : prefixEvents = 0 → H ≤ prefixLoss) :
    let withEvent := 1 + (bs.length - (L-F)/k)
    min withEvent (if H ≤ L then bs.length - (L-H)/k else withEvent) ≤ events := by
  dsimp
  by_cases he : prefixEvents = 0
  · have paid := silent he
    rw [if_pos (show H ≤ L by omega)]
    apply Nat.le_trans (Nat.min_le_right _ _)
    exact goodputFloor hk bs (by omega) (by omega)
  · apply Nat.le_trans (Nat.min_le_left _ _)
    have hh := goodputFloor hk bs (events := events-1) (allowable := L) (forced := F)
      (by omega) (by omega)
    omega

#print axioms pricedPrefix
#print axioms startSum
#print axioms forcedStartLoss
#print axioms prefixPacking


/-! The 10-request rotating benchmark. One tick is 5 ms, one permit
    is 8 units. The lane has rate 12 per tick and cap 480. The root
    can use the same partition, leaving its extra entitlement idle. -/

/-- The first 30 requests force three rates whose sum exceeds the
    lane. scale permits arbitrary rational precision. -/
theorem rotatingLower (r0 r1 r2 scale : Nat) (positive : 0 < scale)
    (quota : r0 + r1 + r2 ≤ 12 * scale)
    (first : 80 * scale ≤ 10 * r0) (second : 80 * scale ≤ 20 * r1)
    (third : 80 * scale ≤ 30 * r2) : False := by omega

def tickCredit (r x : Nat) := min 120 (x+r)

def clears (r x : Nat) : List Nat → Bool
  | [] => true
  | p :: ps => decide (p ≤ tickCredit r x) && clears r (tickCredit r x - p) ps

def finishCredit (r x : Nat) : List Nat → Nat
  | [] => x
  | p :: ps => finishCredit r (tickCredit r x - p) ps

theorem moreCredit {r x y : Nat} (amount : x ≤ y) (ds : List Nat)
    (feasible : clears r x ds = true) :
    clears r y ds = true ∧ finishCredit r x ds ≤ finishCredit r y ds := by
  induction ds generalizing x y with
  | nil => exact ⟨rfl, amount⟩
  | cons p ps ih =>
    simp only [clears, Bool.and_eq_true, decide_eq_true_eq] at feasible
    have bigger : tickCredit r x ≤ tickCredit r y := by unfold tickCredit; omega
    have h := ih (x := tickCredit r x - p) (y := tickCredit r y - p) (by omega) feasible.2
    simp only [clears, Bool.and_eq_true, decide_eq_true_eq, finishCredit]
    exact ⟨⟨Nat.le_trans feasible.1 bigger, h.1⟩, h.2⟩

def repeats (ds : List Nat) : Nat → List Nat
  | 0 => []
  | n+1 => ds ++ repeats ds n

theorem clearsAppend (r x : Nat) (a b : List Nat) :
    clears r x (a ++ b) = (clears r x a && clears r (finishCredit r x a) b) := by
  induction a generalizing x with
  | nil => simp [clears, finishCredit]
  | cons p ps ih => simp [clears, finishCredit, ih, Bool.and_assoc]

theorem repeatFeasible (ds : List Nat) (x : Nat)
    (ok : clears 3 x ds = true) (grows : x ≤ finishCredit 3 x ds) (n : Nat) :
    clears 3 x (repeats ds n) = true := by
  induction n with
  | zero => rfl
  | succ n ih =>
    rw [repeats, clearsAppend, ok, (moreCredit grows _ ih).1]
    rfl

def chargeSequence (start len w : Nat) :=
  (List.range len).map fun i => if ((start + i) / 10) % 4 = w then 8 else 0

def warm (w : Nat) := chargeSequence 0 20 w
def cycle40 (w : Nat) := chargeSequence 21 40 w
def seedCredit : Nat → Nat
  | 2 => 48
  | 3 => 24
  | _ => 0

/-- The pooled event is request 21 on worker 2. Settle at its
    timestamp before debiting it. Allocate no more than what remains. -/
theorem rotatingHandoff :
    8 + 4 ≤ 12 ∧ 4 * 120 ≤ 480 ∧ 4 * 3 ≤ 12 ∧
    clears 8 0 (warm 0) = true ∧ clears 4 0 (warm 1) = true ∧
    clears 0 0 (warm 2) = true ∧ clears 0 0 (warm 3) = true ∧
    chargeSequence 20 1 2 = [8] ∧
    8 + seedCredit 0 + seedCredit 1 + seedCredit 2 + seedCredit 3 ≤
      tickCredit 8 (finishCredit 8 0 (warm 0)) + tickCredit 4 (finishCredit 4 0 (warm 1)) := by
  decide +kernel

theorem rotatingTail (w n : Nat) (hw : w < 4) :
    clears 3 (seedCredit w) (repeats (cycle40 w) n) = true := by
  apply repeatFeasible
  all_goals
    have cases : w = 0 ∨ w = 1 ∨ w = 2 ∨ w = 3 := by omega
    rcases cases with h|h|h|h <;> subst w <;> decide +kernel

#print axioms rotatingLower
#print axioms moreCredit
#print axioms clearsAppend
#print axioms repeatFeasible
#print axioms rotatingHandoff
#print axioms rotatingTail

/-! Online comparison. A silent cell starts with at most its cap. Each
    (elapsed, charge) step includes all debits of the chosen worker. Use
    common-denominator units, including the fractional refill remainder. -/
abbrev CellTrace := List (Nat × Nat)

def servesCell (cap rate : Nat) : Nat → CellTrace → Prop
  | _, [] => True
  | x, (dt, c) :: ds =>
    c ≤ min cap (x + dt * rate) ∧ servesCell cap rate (min cap (x + dt * rate) - c) ds

theorem largerCell {c r x C R X : Nat} (hc : c ≤ C) (hr : r ≤ R)
    (ds : CellTrace) (hx : x ≤ X) (ok : servesCell c r x ds) : servesCell C R X ds := by
  induction ds generalizing x X with
  | nil => trivial
  | cons d ds ih =>
    rcases d with ⟨t, a⟩
    simp only [servesCell] at *
    have hm := Nat.mul_le_mul_left t hr
    have h : min c (x + t*r) ≤ min C (X + t*R) := by omega
    exact ⟨Nat.le_trans ok.1 h, ih (Nat.sub_le_sub_right h a) ok.2⟩

structure Menu where
  cap : Option Nat → Nat → Nat
  rate : Option Nat → Nat → Nat
  coldCap : ∀ p w, p ≠ some w → cap p w ≤ cap none w
  coldRate : ∀ p w, p ≠ some w → rate p w ≤ rate none w

def canPay (m : Menu) (p : Option Nat) (w : Nat) (ds : CellTrace) :=
  servesCell (m.cap p w) (m.rate p w) (m.cap p w) ds

/-- First failure leaves only the matching hot split. The second rules
    that out, even granting a full reset at the beginning of each window. -/
theorem excludeMenu (m : Menu) (u v : Nat) (a b : CellTrace)
    (first : ¬ canPay m none u a) (second : ¬ canPay m (some u) v b)
    (p : Option Nat) : ¬ (canPay m p u a ∧ canPay m p v b) := by
  intro h
  by_cases eq : p = some u
  · subst p
    exact second h.2
  · have cap := m.coldCap p u eq
    exact first (largerCell cap (m.coldRate p u eq) a cap h.1)

structure RoundCost (m : Menu) where
  u : Nat
  v : Nat
  a : CellTrace
  b : CellTrace
  first : ¬ canPay m none u a
  second : ¬ canPay m (some u) v b
  events : Nat
  missed : Nat
  silent : events + missed = 0 → ∃ p, canPay m p u a ∧ canPay m p v b

/-- Charge pairs on disjoint intervals for one budget. The comparator
    may skip requests, at a price of one unit per omitted service. -/
theorem menuPairs {m : Menu} (xs : List (RoundCost m)) :
    xs.length ≤ total RoundCost.events xs + total RoundCost.missed xs := by
  induction xs with
  | nil => simp [total]
  | cons x xs ih =>
    have pos : 0 < x.events + x.missed := by
      apply Nat.pos_of_ne_zero
      intro h
      obtain ⟨p, ok⟩ := x.silent (by omega)
      exact excludeMenu m x.u x.v x.a x.b x.first x.second p ok
    simp [total] at *
    omega

theorem menuSwitches {m : Menu} (xs : List (RoundCost m)) {z opt loss : Nat}
    (alternates : z ≤ 2 * xs.length + 1)
    (disjoint : total RoundCost.events xs ≤ opt)
    (omissions : total RoundCost.missed xs ≤ loss) :
    z ≤ 2 * (opt + loss) + 1 := by
  have := menuPairs xs
  omega

theorem menuAttempts (changes : List Nat) {opt loss attempts residual : Nat}
    (cover : attempts ≤ residual + changes.sum)
    (perBudget : ∀ z ∈ changes, z ≤ 2 * (opt + loss) + 1) :
    attempts ≤ residual + changes.length * (2 * (opt + loss) + 1) := by
  suffices h : changes.sum ≤ changes.length * (2 * (opt + loss) + 1) by omega
  clear cover
  induction changes with
  | nil => simp
  | cons z zs ih =>
    have h := perBudget z (by simp)
    have t := ih (fun v hv => perBudget v (by simp [hv]))
    rw [List.sum_cons, List.length_cons, Nat.succ_mul]
    omega

theorem menuConservation (pool peers cold : Nat) (h : peers * cold ≤ pool) :
    pool - peers * cold + peers * cold = pool := Nat.sub_add_cancel h

/-! Unrestricted rational partitions. At each phase, scale the previous
    feasible interval into 32 subintervals. Base = 32 times its old left
    numerator. The two workers receive a and b scaled refill units in n
    slots, one permit costs q. A silent allocation can bank at most 8q.
    A server of all requests must coordinate even with this head start. -/
theorem adversaryChoice (base n a b q : Nat) (hq : 0 < q)
    (room : base + 32 ≤ n) (rate : a + b ≤ n * q) :
    ∃ k, base ≤ k ∧ k + 1 ≤ base + 32 ∧ k < n ∧
      (8 * q + a < k * q ∨ 8 * q + b < (n - k) * q) := by
  by_cases h : a ≤ base * q + 16 * q
  · refine ⟨base + 31, by omega, by omega, by omega, Or.inl ?_⟩
    rw [Nat.add_mul]
    omega
  · refine ⟨base, by omega, by omega, by omega, Or.inr ?_⟩
    rw [Nat.sub_mul]
    omega

/-- Any window of t slots has A count in (tk/n - 1, tk/n + 1).
    A fixed final split gives A between k and k+1 units per n slots.
    Bounds allow one slot less refill between the first and last calls. -/
theorem phaseWindow (n t k count paidA paidB : Nat)
    (length : t ≤ n) (positive : 0 < t)
    (low : t*k < count*n + n) (high : count*n < t*k + n)
    (A : t*k ≤ paidA) (B : t*n ≤ paidB + t*k + t) :
    count*n ≤ paidA + 2*n ∧ (t-count)*n ≤ paidB + 2*n := by
  rw [Nat.sub_mul]
  omega

theorem floorSpread (i t k n : Nat) (hn : 0 < n) :
    let a := (i+t)*k/n - i*k/n
    t*k < a*n + n ∧ a*n < t*k + n := by
  have x := Nat.div_add_mod (i*k) n
  have y := Nat.div_add_mod ((i+t)*k) n
  have u := Nat.mod_lt (i*k) hn
  have v := Nat.mod_lt ((i+t)*k) hn
  rw [Nat.add_mul] at y v
  simp only [Nat.add_mul, Nat.sub_mul, Nat.mul_comm n] at *
  omega

/-- No horizon-independent additive constant can absorb a paid event
    per phase when the single static offline split costs zero. -/
theorem phaseGap (costs : List Nat) (positive : ∀ x ∈ costs, 0 < x)
    (factor offset : Nat) (long : offset < costs.length) :
    factor * 0 + offset < costs.sum := by
  suffices h : costs.length ≤ costs.sum by omega
  clear long
  induction costs with
  | nil => simp
  | cons x xs ih =>
    have h := positive x (by simp)
    have t := ih (fun v hv => positive v (by simp [hv]))
    simp only [List.sum_cons, List.length_cons]
    omega

#print axioms largerCell
#print axioms excludeMenu
#print axioms menuPairs
#print axioms menuSwitches
#print axioms menuAttempts
#print axioms menuConservation
#print axioms adversaryChoice
#print axioms phaseWindow
#print axioms floorSpread
#print axioms phaseGap

/-- A game of arbitrary finite depth. At every node the online allocation
    can depend on all previous choices. Each child interval [k,k+1]/(32d)
    is contained in the parent [l,l+1]/d and stays in [1/4,1/2]. -/
def forcesPhases (l d : Nat) : Nat → Prop
  | 0 => True
  | m + 1 =>
    ∀ a b q : Nat, 0 < q → a + b ≤ (32*d)*q →
    ∃ k, 32*l ≤ k ∧ k+1 ≤ 32*l+32 ∧
      (8*q + a < k*q ∨ 8*q + b < (32*d-k)*q) ∧
      forcesPhases k (32*d) m

theorem nestedChoices (l d m : Nat) (lo : d ≤ 4*l) (hi : 2*(l+1) ≤ d) :
    forcesPhases l d m := by
  induction m generalizing l d with
  | zero => trivial
  | succ m ih =>
    intro a b q pos h
    obtain ⟨k, lower, upper, _, fail⟩ :=
      adversaryChoice (32*l) (32*d) a b q pos (by omega) h
    exact ⟨k, lower, upper, fail, ih k (32*d) (by omega) (by omega)⟩

/-- Offline constructive invariant. Use the final denominator N as one permit.
    K is the phase's left numerator scaled into final units, s the scaled
    width and j the elapsed slots times s. r,r' are the final private rates.
    u,v are successive floor remainders in final units. A's charge x is the
    floor increment times N. Track empty space after each capped refill and
    debit. The bounds are inductive from full cells with j=u=0. -/
theorem offlineStep (N K s j r r' u v x A B : Nat)
    (width : j+s ≤ N) (ra : K ≤ r) (rb : N ≤ r'+K+s)
    (next : v < N) (charge : x ≤ N) (floorEq : u+K = v+x)
    (ha : A+u ≤ 2*N) (hb : B ≤ N+u+j) :
    let nextA := A-r+x
    let nextB := B-r'+(N-x)
    nextA+v ≤ 2*N ∧ nextB ≤ N+v+(j+s) ∧ nextA ≤ 4*N ∧ nextB ≤ 4*N := by
  dsimp
  omega

theorem betweenPhases (N r debt : Nat) (quarter : N ≤ 4*r) (cap : debt ≤ 4*N) :
    debt - 16*r = 0 := by omega

#print axioms nestedChoices
#print axioms offlineStep
#print axioms betweenPhases

/-!
Certified incremental pairs. All credit quantities below are in subunits
of one nano-permit (a permit is 10^18). Times are relative to scan start.
-/

/-- Add a sampled cell to a partial upper bound. Held loans are included
    once at their source. Later settlement, spending and clipping are safe. -/
theorem appendSample (prior observed rate t cell sample cellRate lag : Nat)
    (prev : prior ≤ observed + t * rate)
    (one : cell ≤ sample + (t - lag) * cellRate) :
    prior + cell ≤ observed + sample + t * (rate + cellRate) := by
  rw [Nat.mul_add]
  have := Nat.mul_le_mul_right cellRate (Nat.sub_le t lag)
  omega

/-- Moving credit between two cells, including refund, preserves the bound.
    Cutover starts a larger rate only after the last old-rate settlement. -/
theorem scanCutover (a b x old new cap cut t : Nat)
    (paid : x ≤ a) (before : old ≤ cap) (after : new ≤ cap) (valid : cut ≤ t) :
    (a-x) + (b+x) + cut*old + (t-cut)*new ≤ a+b+t*cap := by
  have h := Nat.mul_le_mul_left cut before
  have k := Nat.mul_le_mul_left (t-cut) after
  have eq : cut*cap + (t-cut)*cap = t*cap := by
    rw [← Nat.add_mul, Nat.add_sub_of_le valid]
  omega

/-- One failed preparation uses debit zero. A completed, irrevocable
    transaction uses debit unit. Fractional residues are part of observed. -/
theorem strictCertificate (observed debit unit rate elapsed live : Nat)
    (positive : 0 < rate) (gap : observed < unit + debit)
    (upper : live + debit ≤ observed + elapsed * rate)
    (fresh : elapsed < 1 + (unit + debit - observed - 1) / rate) :
    live < unit := by
  have h : elapsed ≤ (unit + debit - observed - 1) / rate := by omega
  have := (Nat.le_div_iff_mul_le positive).mp h
  omega

/-- Swapping offset one with a saved offset is its own inverse, so the
    reservation prefix and the refund prefix visit the same distinct peers. -/
def swapDonor (hint i : Nat) : Nat :=
  if hint ≤ 1 then i else if i = 1 then hint else if i = hint then 1 else i

theorem swapDonorPermutation (hint i n : Nat) (within : hint < n) (peer : 0 < i ∧ i < n) :
    swapDonor hint (swapDonor hint i) = i ∧
    0 < swapDonor hint i ∧ swapDonor hint i < n := by
  unfold swapDonor
  repeat' first | omega | split

/-- p is the number of peers. Count borrower entry, reservation prefix,
    optional evidence suffix, and either restoration OR two transfer passes. -/
theorem writerVisits (p pre suffix restore shrink grow : Nat)
    (covered : pre + suffix ≤ p) (refund : restore ≤ pre)
    (decrease : shrink ≤ p) (increase : grow ≤ p)
    (disjoint : restore = 0 ∨ (shrink = 0 ∧ grow = 0)) :
    1 + pre + suffix + restore + shrink + grow ≤
      1 + 2*p + (if shrink + grow = 0 then 0 else p) := by
  split <;> omega

/-- A writer rereads the deadline before scanning. For any d > 0 select
    only failed scans publishing at least d. The next selected start cannot
    precede the previous deadline. Other events need not be separated. -/
inductive SpacedStarts (d : Nat) : Nat → Nat → Prop where
  | start (t : Nat) : SpacedStarts d 1 t
  | next {k t u : Nat} : SpacedStarts d k t → t+d ≤ u → SpacedStarts d (k+1) u

theorem sweepCount (d k t : Nat) (positive : 0 < d) (trace : SpacedStarts d k t) :
    k ≤ t / d + 1 := by
  suffices (k-1) * d ≤ t by
    have := (Nat.le_div_iff_mul_le positive).mpr this
    omega
  induction trace with
  | start => simp
  | @next k t u _ gap ih =>
    have hk : k ≤ k-1+1 := by omega
    have h := Nat.mul_le_mul_right d hk
    rw [Nat.add_mul, Nat.one_mul] at h
    simp only [Nat.add_sub_cancel]
    omega

/-- Sum for a static route. q counts borrower-only entries, e covers
    exceptional scans, g ordinary successful scans, b redistribution passes
    counted as pairs. Any number of early denials adds zero visits. -/
theorem overloadVisits (p d k t q e g b visits : Nat) (positive : 0 < d)
    (trace : SpacedStarts d k t)
    (work : visits ≤ q + (k+e+g)*(1+2*p) + b*p) :
    visits ≤ q + (t/d+1+e+g)*(1+2*p) + b*p := by
  have hk := sweepCount d k t positive trace
  have h := Nat.mul_le_mul_right (1+2*p) (show k+e+g ≤ t/d+1+e+g by omega)
  omega

#print axioms appendSample
#print axioms scanCutover
#print axioms strictCertificate
#print axioms swapDonorPermutation
#print axioms writerVisits
#print axioms sweepCount
#print axioms overloadVisits

/-- Grant-free saturation on one static route. The trace begins immediately
    before the first failed sweep. Each such sweep arms a certificate lasting
    at least d from its start. At publication, at most c other calls have
    passed their local check. A queued reread consumes one of those calls.
    Early denials stutter. Expiry enables another sweep. Indices are sweep
    count, last start, outstanding calls and cumulative visits. -/
inductive Saturated (p c d : Nat) : Nat → Nat → Nat → Nat → Prop where
  | initial {t q v} : q ≤ c → v ≤ 1+2*p → Saturated p c d 1 t q v
  | early {k t q v} : Saturated p c d k t q v → Saturated p c d k t q v
  | queued {k t q v} : Saturated p c d k t (q+1) v → Saturated p c d k t q (v+1)
  | expired {k t q v u r w} : Saturated p c d k t q v →
      t+d ≤ u → r ≤ c → w ≤ 1+2*p → Saturated p c d (k+1) u r (v+w)

theorem saturatedWork (p c d k t q v : Nat) (positive : 0 < d)
    (trace : Saturated p c d k t q v) :
    v ≤ (t/d+1) * (1+2*p+c) := by
  have invariant : SpacedStarts d k t ∧ v+q ≤ k*(1+2*p+c) := by
    induction trace with
    | initial h j => exact ⟨.start _, by rw [Nat.one_mul]; omega⟩
    | early _ ih => exact ih
    | queued _ ih => exact ⟨ih.1, by omega⟩
    | expired _ gap waiting work ih =>
      exact ⟨.next ih.1 gap, by rw [Nat.add_mul, Nat.one_mul]; omega⟩
  have h := Nat.mul_le_mul_right (1+2*p+c) (sweepCount d k t positive invariant.1)
  omega

#print axioms saturatedWork

/-! Asynchronous route ownership. These are induction steps for a scan
    over any number of slots. A slot contributes integer balances and
    locally carried fractional credit. The new and old partitions have
    the same aggregate endpoints. -/

/-- Cumulative rounding is monotone and telescopes exactly. -/
theorem asyncPartition (amount lo hi scale : Nat) (mono : lo ≤ hi) (pos : 0 < scale) :
    let a := amount * lo / scale
    let b := amount * hi / scale
    a + (b-a) = b ∧ (hi = scale → b = amount) := by
  dsimp
  have h : amount * lo / scale ≤ amount * hi / scale :=
    (Nat.le_div_iff_mul_le pos).mpr (Nat.le_trans (Nat.div_mul_le_self _ _) (Nat.mul_le_mul_left amount mono))
  constructor
  · omega
  · intro e
    rw [e, Nat.mul_div_cancel _ pos]

/-- The scan retires excess cap before publishing new cap. In-flight
    balance never exceeds the cap already removed. -/
theorem asyncRetire (credit cap target flight retired : Nat)
    (valid : credit ≤ cap) (backed : flight ≤ retired) :
    let moved := credit - target
    let cut := cap - target
    credit - moved ≤ min cap target ∧
    flight + moved ≤ retired + cut ∧
    (credit - moved) + (flight + moved) = credit + flight ∧
    min cap target + (retired + cut) = cap + retired := by
  dsimp
  omega

/-- The donor passes cannot remove more than the subsequent expansions.
    The equality is maintained by summing this identity over workers. -/
theorem asyncHeadroom (old new removed added : Nat)
    (balance : old + added = new + removed) (a b : Nat) :
    (old + a) + (added + (b-a)) = (new + b) + (removed + (a-b)) ∧
    (old = new → added = removed) := by omega

/-- The receiver can refill and spend arbitrarily at its smaller cap
    before the visit. Credit in transit still fits in the new space. -/
theorem asyncInstall (credit cap grow flight remaining : Nat)
    (valid : credit ≤ cap) (backed : flight ≤ remaining) (room : grow ≤ remaining) :
    let moved := min flight grow
    credit + moved ≤ cap + grow ∧
    flight - moved ≤ remaining - grow ∧
    (credit + moved) + (flight - moved) = credit + flight ∧
    (grow = remaining → flight - moved = 0) := by
  dsimp
  omega

/-- At a common cutoff the partially installed rate never overshoots.
    The dual argument for decreases follows by swapping old and new. -/
theorem asyncPartialRate (rest current next available : Nat)
    (target : rest + next ≤ available) :
    rest + min current next ≤ available := by omega

/-- Only the intersection of local route credit and keyed credit can
    authorize a spend. Spare credit elsewhere is deliberately irrelevant. -/
theorem asyncAtomic (route account peer unit : Nat) (pos : 0 < unit) :
    let spend := if unit ≤ route ∧ unit ≤ account then unit else 0
    route - spend + peer + spend = route + peer ∧
    account - spend + spend = account ∧
    (spend = 0 ↔ route < unit ∨ account < unit) := by
  dsimp
  split <;> omega

/-- One sample and at most two ownership visits per active cell per pass.
    Local decisions cannot add a writer visit regardless of offered load. -/
inductive AsyncWork (cells : Nat) : Nat → Nat → Prop where
  | init : AsyncWork cells 0 0
  | admit {k v} : AsyncWork cells k v → AsyncWork cells k v
  | pass {k v cut grow} : AsyncWork cells k v → cut ≤ cells → grow ≤ cells →
      AsyncWork cells (k+1) (v+cells+cut+grow)

theorem asyncWorkBound (cells k visits : Nat) (t : AsyncWork cells k visits) :
    visits ≤ k * (3*cells) := by
  induction t with
  | init => simp
  | admit _ ih => exact ih
  | pass _ _ _ ih => rw [Nat.add_mul, Nat.one_mul]; omega

#print axioms asyncPartition
#print axioms asyncRetire
#print axioms asyncHeadroom
#print axioms asyncInstall
#print axioms asyncPartialRate
#print axioms asyncAtomic
#print axioms asyncWorkBound

/-- The static shortcut uses permits per second, while the general refill
    divides the full fixed-point product. No residue is generated. -/
theorem staticRefill (dt rate : Nat) :
    dt * (rate * 1000000000) / 1000000000 = dt * rate ∧
    dt * (rate * 1000000000) % 1000000000 = 0 := by
  rw [← Nat.mul_assoc]
  simp

/-- Bounds before the rebase test, including the first value requiring
    fallback. This also justifies comparing next against MAX in signed Java. -/
theorem staticFits (clock dt rate : Nat) (hc : clock < 1000000000000000000)
    (ht : dt ≤ 1000000000) (hr : rate ≤ 1000000000) :
    clock + dt * rate < 9223372036854775807 := by
  have bound := Nat.mul_le_mul ht hr
  omega

/-- Epoch selection is independent of when a queued caller sampled its
    timestamp. The division is shared because the window is limiter-wide. -/
theorem staticEpoch (sample effective window : Int) :
    (if sample = effective then sample / window else effective / window)
      = effective / window := by
  split
  · subst sample; rfl
  · rfl

/-- The physical stores occur under both locks. Project the pending
    account debit at the route write and discharge it before either unlock.
    Inputs are available credit after the common-time refill. -/
theorem sharedLinearize (r a cost : Nat) (pos : 0 < cost) :
    let due := if cost ≤ r ∧ cost ≤ a then cost else 0
    let projected := (r - due, a - due)
    (due = 0 ↔ r < cost ∨ a < cost) ∧
    projected.1 + due = r ∧ projected.2 + due = a ∧
    (r - due, (a - due) - 0) = projected := by
  dsimp
  by_cases h : cost ≤ r ∧ cost ≤ a
  · simp [h, Nat.sub_add_cancel h.1, Nat.sub_add_cancel h.2] <;> omega
  · simp [h] <;> omega

#print axioms staticRefill
#print axioms staticFits
#print axioms staticEpoch
#print axioms sharedLinearize

/-- A route tenure contains one direct decision and at most one decision
    per slot. A failed attempt to obtain the account, an empty slot or a
    withdrawal consumes a visit but leaves the balances unchanged. The
    balances below project onto the route and any one selected account.
    Credits count actual post-clipping refill during the tenure. -/
inductive Sweep (r₀ a₀ : Nat) : Nat → Nat → Nat → Nat → Nat → Nat → Nat → Prop where
  | init : Sweep r₀ a₀ 0 r₀ a₀ 0 0 0 0
  | visit {i r a x y g k rx ay d hit} :
    Sweep r₀ a₀ i r a x y g k → d ≤ 1 → d ≤ r + rx → hit ≤ d → hit ≤ a + ay →
    Sweep r₀ a₀ (i+1) (r+rx-d) (a+ay-hit) (x+rx) (y+ay) (g+d) (k+hit)

theorem sweepConservation (r₀ a₀ i r a x y g k : Nat) (h : Sweep r₀ a₀ i r a x y g k) :
    r + g = r₀ + x ∧ a + k = a₀ + y ∧ k ≤ g ∧ g ≤ i := by
  induction h with
  | init => simp
  | visit _ _ _ _ _ ih => omega

theorem sweepBound (r₀ a₀ i r a x y g k slots : Nat) (h : Sweep r₀ a₀ i r a x y g k)
    (limit : i ≤ 1 + slots) : k ≤ g ∧ g ≤ 1 + slots := by
  have inv := sweepConservation r₀ a₀ i r a x y g k h
  omega

/-- Successful withdrawal and exchange are exclusive. After an exchange,
    the caller may retry only if the helper could not acquire the stripe. -/
theorem oneExecutor (claimed busy : Bool) :
    let helper := if claimed && !busy then 1 else 0
    let direct := if !claimed || busy then 1 else 0
    helper + direct = 1 := by
  cases claimed <;> cases busy <;> decide

#print axioms sweepConservation
#print axioms sweepBound
#print axioms oneExecutor

/-- One synchronous pair at the commit point. The worker has already
    reserved any donor credit. A successful debit either stores the exact
    deadline or raises every overflow row. No page grants route credit. -/
theorem segmentedPairCommit (now truth cold cost cap localCredit held donor spent issued : Nat)
    (exact : Option Nat) (stored : Bool) (raised : Nat)
    (prior : SharedMemory.safe now truth exact cold)
    (balance : localCredit + held + donor + spent = issued)
    (funded : cost ≤ localCredit + held) (positive : 0 < cost)
    (admit : max now (SharedMemory.authority now exact cold) + cost ≤ now + cap)
    (spill : stored = false → max now (SharedMemory.authority now exact cold) + cost ≤ raised) :
    let next := max now (SharedMemory.authority now exact cold) + cost
    localCredit + held - cost + donor + (spent + cost) = issued ∧
    max now truth + cost ≤ now + cap ∧
    SharedMemory.safe now (max now truth + cost)
      (if stored then some next else none) (if stored then cold else raised) := by
  unfold SharedMemory.safe at prior
  dsimp only
  refine ⟨by omega, by omega, ?_⟩
  cases stored with
  | false =>
    have := spill rfl
    simp only [SharedMemory.safe, Bool.false_eq_true, if_false, SharedMemory.authority]
    omega
  | true =>
    have live : now < max now (SharedMemory.authority now exact cold) + cost := by omega
    simp only [SharedMemory.safe, if_true]
    rw [SharedMemory.authority, if_pos live]
    omega

/-- If a fresh account probe rejects after a donor reservation, return
    the held amount exactly once. No deadline publication is needed. -/
theorem segmentedPairAbort (localCredit held donor spent issued : Nat)
    (balance : localCredit + held + donor + spent = issued) :
    localCredit + (donor + held) + spent = issued := by omega

#print axioms segmentedPairCommit
#print axioms segmentedPairAbort

/-- Transfer one page to this stripe, keeping sibling stripes and other
    policies fixed. The two serialized checks protect independent limits. -/
theorem borrowAdaptivePage (stripe siblings others remaining free cap arena : Nat)
    (policy : stripe + siblings + remaining = cap)
    (pool : stripe + siblings + others + free = arena)
    (available : 0 < free) (eligible : 0 < remaining) :
    stripe + 1 + siblings + (remaining - 1) = cap ∧
    stripe + 1 + siblings + others + (free - 1) = arena ∧
    stripe + 1 + siblings ≤ cap := by omega

theorem refundAdaptivePage (stripe siblings others remaining free cap arena : Nat)
    (policy : stripe + siblings + remaining = cap)
    (pool : stripe + siblings + others + free = arena)
    (owned : 0 < stripe) :
    stripe - 1 + siblings + (remaining + 1) = cap ∧
    stripe - 1 + siblings + others + (free + 1) = arena := by omega

/-- A lower bound on whole deadlines survives translation and saturation.
    Strict inequality leaves the fractional equality case to the slow path. -/
theorem noRecoveryBeforeFloor (floor deadline origin now : Nat)
    (bound : floor ≤ deadline) (skip : now < floor - origin) :
    now < deadline - origin := by omega

/-- Compaction moves indices but adds no keys. A miss with room before
    compaction still has room afterwards, without another chain walk. -/
theorem preparedChainRoom (depth removed : Nat) (room : depth < 32) :
    depth - removed + 1 ≤ 32 := by omega

#print axioms borrowAdaptivePage
#print axioms refundAdaptivePage
#print axioms noRecoveryBeforeFloor
#print axioms preparedChainRoom

/- A fixed-order, work-conserving serial resource, in time quanta.
   Wait includes unfinished service, not the caller's own post-release work.
   Comparing different request orders or unconstrained pauses is invalid. -/
def backlog (wait service gap : Nat) := wait + service - gap

theorem backlogMonotone (w v h k gap : Nat) (hw : w ≤ v) (hh : h ≤ k) :
    backlog w h gap ≤ backlog v k gap := by unfold backlog; omega

def drainTrace (w : Nat) : List (Nat × Nat) → Nat
  | [] => w
  | (h, a) :: xs => drainTrace (backlog w h a) xs

inductive MatchedHolds : List (Nat × Nat) → List (Nat × Nat) → Prop where
  | nil : MatchedHolds [] []
  | cons {x y a : Nat} {xs ys : List (Nat × Nat)} :
      x ≤ y → MatchedHolds xs ys → MatchedHolds ((x,a)::xs) ((y,a)::ys)

theorem prefixWait (w v : Nat) (xs ys : List (Nat × Nat)) (start : w ≤ v)
    (matched : MatchedHolds xs ys) :
    drainTrace w xs ≤ drainTrace v ys := by
  induction matched generalizing w v with
  | nil => exact start
  | cons hs _ ih => exact ih _ _ (backlogMonotone _ _ _ _ _ start hs)

/-- A separate arrival envelope measured in units of time. Charge the
    entire hold including blocking, handoff and pauses. Regenerate one
    unit per elapsed quantum. A request burst allowance alone cannot
    supply this hypothesis for the admission engine. -/
theorem boundedSerialWait (burst credit wait charge service gap : Nat)
    (inv : wait + credit ≤ burst) (fits : charge ≤ credit)
    (cost : service ≤ charge) :
    wait + service ≤ burst ∧
    backlog wait service gap + min burst (credit - charge + gap) ≤ burst := by
  unfold backlog
  omega

#print axioms boundedSerialWait

/-- The pause and handoff overhead must fit the work moved off the route. -/
theorem splitHold (common moved overhead oldPause newPause : Nat)
    (budget : overhead + newPause ≤ moved + oldPause) :
    common + overhead + newPause ≤ common + moved + oldPause := by omega

/-- Even a strictly shorter hold need not improve completion if it
    delays release of the keyed stripe or a worker is descheduled. -/
theorem splitCompletion (oldWait newWait core moved extra : Nat) :
    newWait + core + moved + extra ≤ oldWait + core + moved ↔
    newWait + extra ≤ oldWait := by omega

theorem arbitraryOwnerDelay (limit core removed : Nat) :
    ∃ pause, backlog 0 (core + pause) 0 > limit + core + removed := by
  exact ⟨limit + removed + 1, by unfold backlog; omega⟩

/-- Exact or conservative overflow writes precede publication. If a
    deferred scan moves or retires a record, all live debt remains covered. -/
theorem afterPairSweep (now required exact cold : Nat)
    (covered : required ≤ now ∨ required ≤ exact ∨ required ≤ cold)
    (retired : exact ≤ now) :
    required ≤ max now cold := by omega

theorem pairObservationDebt (paid observed pending : Nat)
    (accounted : observed + pending = paid) (held : 0 < pending) :
    observed + 1 + (pending - 1) = paid := by omega

#print axioms backlogMonotone
#print axioms prefixWait
#print axioms splitHold
#print axioms splitCompletion
#print axioms arbitraryOwnerDelay
#print axioms afterPairSweep
#print axioms pairObservationDebt

end Synchronization
end RatebraidFormal
