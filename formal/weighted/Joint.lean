import Std

/- Coordinates are budgets. A and B are whole feasible settlement vectors.
   H is the number of older reservations that may remain live at admission.
   M is the common hold. At a full FIFO, a success settles the oldest job.
   No periodic drain inside one burst. -/
namespace Joint
variable {I : Type}
abbrev Vec (I : Type) := I → Nat
abbrev Stream (I : Type) := Nat → Vec I

def paired (a b : Vec I) (s : Stream I) : Prop :=
  ∀ k, (s (2*k) = a ∧ s (2*k+1) = b) ∨ (s (2*k) = b ∧ s (2*k+1) = a)

def freeOrder (a b : Vec I) (s : Stream I) : Prop := ∀ k, s k = a ∨ s k = b

def phase (a b : Vec I) : Stream I := fun k => if k % 2 = 0 then a else b

theorem legal (a b : Vec I) : paired a b (phase a b) ∧ paired a b (phase b a) := by
  constructor <;> intro k
  · left; simp [phase, show (2*k+1)%2 ≠ 0 by omega]
  · right; simp [phase, show (2*k+1)%2 ≠ 0 by omega]

def total (s : Stream I) (i : I) : Nat → Nat
  | 0 => 0
  | n+1 => total s i n + s n i

def peak (a b : Vec I) (i : I) (n : Nat) :=
  (a i + b i) * (n / 2) + (if n%2 = 0 then 0 else max (a i) (b i))

theorem even {a b : Vec I} {s : Stream I} (h : paired a b s) (i : I) (k : Nat) :
    total s i (2*k) = (a i + b i)*k := by
  induction k with
  | zero => simp [total]
  | succ k ih =>
    rw [Nat.mul_succ, total, total, ih, Nat.mul_succ]
    rcases h k with ⟨x,y⟩ | ⟨x,y⟩ <;> rw [x,y] <;> omega

theorem pairedMax {a b : Vec I} {s : Stream I} (h : paired a b s) (i : I) (n : Nat) :
    total s i n ≤ peak a b i n := by
  unfold peak
  split
  · rw [Nat.add_zero]
    exact Nat.le_of_eq ((congrArg (total s i) (show n = 2*(n/2) by omega)).trans (even h i _))
  · have e := even h i (n/2)
    have g : total s i n = total s i (2*(n/2)) + s (2*(n/2)) i := by
      exact (congrArg (total s i) (show n = 2*(n/2)+1 by omega))
    rw [g,e]
    rcases h (n/2) with ⟨x,_⟩ | ⟨x,_⟩ <;> rw [x] <;> omega

theorem attain (a b : Vec I) (i : I) (n : Nat) :
    ∃ s, paired a b s ∧ total s i n = peak a b i n := by
  have aux : ∀ s, paired a b s → (∀ j, s (2*j) i = max (a i) (b i)) →
      total s i n = peak a b i n := by
    intro s h q
    unfold peak
    split
    · rw [Nat.add_zero]
      exact (congrArg (total s i) (show n = 2*(n/2) by omega)).trans (even h i _)
    · have g : total s i n = total s i (2*(n/2)) + s (2*(n/2)) i :=
        congrArg (total s i) (show n = 2*(n/2)+1 by omega)
      rw [g, even h, q]
  by_cases h : b i ≤ a i
  · exact ⟨_, (legal a b).1, aux _ (legal a b).1 (by intro j; simp [phase, Nat.max_eq_left h])⟩
  · exact ⟨_, (legal a b).2, aux _ (legal a b).2 (by intro j; simp [phase, Nat.max_eq_right (by omega : a i ≤ b i)])⟩


def box (a b : Vec I) (i : I) (n : Nat) := max (a i) (b i) * n

theorem unrestricted (a b : Vec I) (i : I) (n : Nat) :
    (∀ s, freeOrder a b s → total s i n ≤ box a b i n) ∧
    (∃ s, freeOrder a b s ∧ total s i n = box a b i n) := by
  constructor
  · intro s h
    unfold box
    induction n with
    | zero => simp [total]
    | succ n ih =>
      rw [total, Nat.mul_succ]
      rcases h n with g | g <;> rw [g] <;> omega
  · have rep : ∀ c : Vec I, total (fun _ => c) i n = c i * n := by
      intro c
      induction n with
      | zero => simp [total]
      | succ n ih => rw [total, ih, Nat.mul_succ]
    by_cases h : b i ≤ a i
    · exact ⟨fun _ => a, fun _ => Or.inl rfl, by rw [rep, box, Nat.max_eq_left h]⟩
    · exact ⟨fun _ => b, fun _ => Or.inr rfl, by rw [rep, box, Nat.max_eq_right (by omega : a i ≤ b i)]⟩

theorem saving (a b : Vec I) (i : I) (n : Nat) :
    peak a b i n + (max (a i) (b i) - min (a i) (b i)) * (n/2) = box a b i n := by
  let x := max (a i) (b i)
  have h : a i + b i + (max (a i) (b i) - min (a i) (b i)) = x + x := by unfold x; omega
  unfold peak box
  split
  · rw [Nat.add_zero, ← Nat.add_mul, h, Nat.add_mul]
    have e := congrArg (fun k => x*k) (show n = n/2+n/2 by omega)
    simp only [Nat.mul_add] at e
    exact e.symm
  · rw [Nat.add_right_comm, ← Nat.add_mul, h, Nat.add_mul]
    have e := congrArg (fun k => x*k) (show n = n/2+n/2+1 by omega)
    simp only [Nat.mul_add, Nat.mul_one] at e
    exact e.symm

/- At decision k (one-based), k-1 jobs were granted. At most H are
   live, so the fullest FIFO has settled (k-H-1) jobs, truncated at 0.
   Earlier FIFO settlement can only lower the stock required. -/
def stock (m : Vec I) (H : Nat) (s : Stream I) (k : Nat) (i : I) :=
  m i * min k (H+1) + total s i (k-(H+1))

def need (m : Vec I) (H : Nat) (bound : I → Nat → Nat) (k : Nat) (i : I) :=
  m i * min k (H+1) + bound i (k-(H+1))

theorem step (m : Vec I) (H : Nat) (s : Stream I) (k : Nat) (i : I) :
    stock m H s (k+1) i = stock m H s k i +
      (if k ≤ H then m i else s (k-(H+1)) i) := by
  unfold stock
  split
  · rw [Nat.min_eq_left (by omega : k+1 ≤ H+1), Nat.min_eq_left (by omega : k ≤ H+1),
        show k+1-(H+1) = 0 by omega, show k-(H+1) = 0 by omega, total, Nat.mul_succ]
    omega
  · rw [Nat.min_eq_right (by omega : H+1 ≤ k+1), Nat.min_eq_right (by omega : H+1 ≤ k),
        show k+1-(H+1) = k-(H+1)+1 by omega, total]
    omega

theorem increasing (m : Vec I) (H : Nat) (s : Stream I) (i : I) (k n : Nat) (h : k ≤ n) :
    stock m H s k i ≤ stock m H s n i := by
  induction n with
  | zero => rw [show k = 0 by omega]; exact Nat.le_refl _
  | succ n ih =>
    by_cases g : k ≤ n
    · specialize ih g
      rw [step]
      omega
    · rw [show k = n+1 by omega]; exact Nat.le_refl _


def Fits (x b : Vec I) := ∀ i, x i ≤ b i

theorem sharp (m a b : Vec I) (H n : Nat) (budget : Vec I) :
    Fits (need m H (peak a b) n) budget ↔
    ∀ s, paired a b s → Fits (stock m H s n) budget := by
  constructor
  · intro h s hs i
    have g := pairedMax hs i (n-(H+1))
    specialize h i
    unfold need at h
    unfold stock
    omega
  · intro h i
    obtain ⟨s,hs,eq⟩ := attain a b i (n-(H+1))
    specialize h s hs i
    unfold stock at h
    unfold need
    rw [eq] at h
    exact h

theorem independentSharp (m a b : Vec I) (H n : Nat) (budget : Vec I) :
    Fits (need m H (box a b) n) budget ↔
    ∀ s, freeOrder a b s → Fits (stock m H s n) budget := by
  constructor
  · intro h s hs i
    have g := (unrestricted a b i (n-(H+1))).1 s hs
    specialize h i
    unfold need at h
    unfold stock
    omega
  · intro h i
    obtain ⟨s,hs,eq⟩ := (unrestricted a b i (n-(H+1))).2
    specialize h s hs i
    unfold stock at h
    unfold need
    rw [eq] at h
    exact h

/- The type stream indexes grants. Failed attempts consume no rights,
   advance no FIFO slot and leave no partial debit. -/
open Classical in
noncomputable def run (m budget : Vec I) (H : Nat) (s : Stream I) (start : Nat) : Nat → Nat
  | 0 => start
  | t+1 =>
    let n := run m budget H s start t
    if Fits (stock m H s (n+1)) budget then n+1 else n

theorem runSpec (m budget : Vec I) (H : Nat) (s : Stream I) (start t k : Nat) :
    k ≤ run m budget H s start t ↔
      k ≤ start ∨ (k ≤ start+t ∧ Fits (stock m H s k) budget) := by
  induction t generalizing k with
  | zero => rw [run]; omega
  | succ t ih =>
    let n := run m budget H s start t
    have old := ih k
    have size : n ≤ start+t := by
      have g := (ih n).mp (Nat.le_refl n)
      omega
    have full : k ≤ n+1 → Fits (stock m H s (n+1)) budget → Fits (stock m H s k) budget :=
      fun l g i => Nat.le_trans (increasing m H s i k (n+1) l) (g i)
    rw [run]
    split
    · rename_i f
      constructor
      · intro le
        exact Or.inr ⟨by omega, full le f⟩
      · rintro (sm | ⟨le,fk⟩)
        · have := old.mpr (Or.inl sm)
          omega
        · cases k with
          | zero => omega
          | succ j =>
            have gj : Fits (stock m H s j) budget :=
              fun i => Nat.le_trans (increasing m H s i j (j+1) (by omega)) (fk i)
            have := (ih j).mpr (Or.inr ⟨by omega,gj⟩)
            omega
    · rename_i no
      constructor
      · intro le
        rcases old.mp le with h | ⟨l,g⟩
        · exact Or.inl h
        · exact Or.inr ⟨by omega,g⟩
      · rintro (sm | ⟨le,fk⟩)
        · exact old.mpr (Or.inl sm)
        · by_cases e : k ≤ n
          · exact e
          · exact (no (fun i => Nat.le_trans (increasing m H s i (n+1) k (by omega)) (fk i))).elim


theorem fitZero (m budget : Vec I) (H : Nat) (s : Stream I) :
    Fits (stock m H s 0) budget := by
  intro i
  simp [stock, total]

theorem delivered (m before after : Vec I) (H z y k : Nat) (s : Stream I)
    (credit : Fits before after) :
    k ≤ run m after H s (run m before H s 0 z) y ↔
      k ≤ z+y ∧ Fits (stock m H s (k-y)) before ∧ Fits (stock m H s k) after := by
  let n := run m before H s 0 z
  have hn : n ≤ z ∧ Fits (stock m H s n) before := by
    have g := (runSpec m before H s 0 z n).mp (Nat.le_refl n)
    rcases g with h | h
    · rw [show n = 0 by omega]
      exact ⟨by omega, fitZero m before H s⟩
    · simpa using h
  rw [runSpec]
  constructor
  · intro h
    have r : k-y ≤ n := by omega
    refine ⟨by omega, fun i => Nat.le_trans (increasing m H s i _ _ r) (hn.2 i), ?_⟩
    rcases h with l | g
    · exact fun i => Nat.le_trans (increasing m H s i k n l) (Nat.le_trans (hn.2 i) (credit i))
    · exact g.2
  · rintro ⟨le,early,late⟩
    have g := (runSpec m before H s 0 z (k-y)).mpr (Or.inr ⟨by omega,early⟩)
    exact Or.inr ⟨by omega, late⟩

/-- Exact robust service test. Failure of either stock constraint supplies
    one legal counterexample stream, even when different budgets bind. -/
theorem delayedSharp (m before after a b : Vec I) (H z y k : Nat) (credit : Fits before after) :
    (∀ s, paired a b s → k ≤ run m after H s (run m before H s 0 z) y) ↔
    k ≤ z+y ∧ Fits (need m H (peak a b) (k-y)) before ∧ Fits (need m H (peak a b) k) after := by
  rw [sharp, sharp]
  constructor
  · intro g
    have h := fun s hs => (delivered m before after H z y k s credit).mp (g s hs)
    exact ⟨(h _ (legal a b).1).1, fun s hs => (h s hs).2.1, fun s hs => (h s hs).2.2⟩
  · rintro ⟨l,pre,post⟩ s hs
    exact (delivered m before after H z y k s credit).mpr ⟨l,pre s hs,post s hs⟩


theorem witness (m before after a b : Vec I) (H z y k : Nat) (credit : Fits before after)
    (bad : ¬ (k ≤ z+y ∧ Fits (need m H (peak a b) (k-y)) before ∧
      Fits (need m H (peak a b) k) after)) :
    ∃ s, paired a b s ∧ run m after H s (run m before H s 0 z) y < k := by
  apply Classical.byContradiction
  intro none
  apply bad
  apply (delayedSharp m before after a b H z y k credit).mp
  intro s hs
  exact Nat.le_of_not_gt (fun h => none ⟨s,hs,h⟩)

#print axioms saving
#print axioms step
#print axioms independentSharp
#print axioms sharp
#print axioms runSpec
#print axioms delayedSharp
#print axioms witness
end Joint


namespace Joint
variable {I : Type}

/- An exact objective for any nonnegative settled coordinate, including
   unrestricted sequences. A prefix that could block the next grant is
   sufficient for the converse even if it would have stopped earlier. -/
theorem totalMono (s : Stream I) (i : I) (n t : Nat) (h : n ≤ t) :
    total s i n ≤ total s i t := by
  induction t with
  | zero => rw [show n = 0 by omega]; exact Nat.le_refl _
  | succ t ih =>
    by_cases l : n ≤ t
    · specialize ih l
      rw [total]
      omega
    · rw [show n = t+1 by omega]; exact Nat.le_refl _

theorem rewardSharp (m budget : Vec I) (H T R : Nat) (i : I) (legalSet : Stream I → Prop) :
    (∀ s, legalSet s → R ≤ total s i (run m budget H s 0 T)) ↔
    ∀ s, legalSet s → ∀ n, n ≤ T → (n = T ∨ ¬ Fits (stock m H s (n+1)) budget) →
      R ≤ total s i n := by
  constructor
  · intro all s ok n _ blocked
    apply Nat.le_trans (all s ok)
    apply totalMono
    apply Nat.le_of_not_gt
    intro exceed
    have h := (runSpec m budget H s 0 T (n+1)).mp exceed
    rcases h with h | ⟨ht,fit⟩
    · omega
    rcases blocked with full | failed
    · omega
    · exact failed fit
  · intro good s ok
    let n := run m budget H s 0 T
    have le : n ≤ T := by
      have h := (runSpec m budget H s 0 T n).mp (Nat.le_refl n)
      omega
    apply good s ok n le
    by_cases h : n = T
    · exact Or.inl h
    · right
      intro affordable
      have := (runSpec m budget H s 0 T (n+1)).mpr (Or.inr ⟨by omega, affordable⟩)
      omega

namespace Example
inductive Axis where
  | tokens | work | bill
open Axis

def vector (t w p : Nat) : Vec Axis
  | tokens => t
  | work => w
  | bill => p

def M := vector 48 5 10
def A := vector 40 2 8
def B := vector 24 4 6
def stock0 := vector 6400 600 1400

theorem unrestrictedWork (T : Nat) (large : 158 ≤ T) (s : Stream Axis) (h : freeOrder A B s) :
    316 ≤ total s work (run M stock0 7 s 0 T) := by
  apply (rewardSharp M stock0 7 T 316 work (freeOrder A B)).mpr _ s h
  intro u ok n le cut
  have cheap : ∀ j, 2*j ≤ total u work j := by
    intro j
    induction j with
    | zero => simp [total]
    | succ j ih =>
      rw [total]
      rcases ok j with e | e <;> rw [e] <;> simp only [A,B,vector] <;> omega
  specialize cheap n
  apply Nat.le_of_not_gt
  intro small
  rcases cut with full | failed
  · omega
  apply failed
  intro i
  have g := (unrestricted A B i (n+1-(7+1))).1 u ok
  have f := totalMono u work (n+1-(7+1)) n (by omega)
  cases i <;> simp only [stock, box, A, B, M, stock0, vector,
    show max 40 24 = 40 by decide, show max 2 4 = 4 by decide, show max 8 6 = 8 by decide] at g ⊢ <;> omega

theorem achieved (T : Nat) (large : 158 ≤ T) :
    ∃ s, freeOrder A B s ∧ total s work (run M stock0 7 s 0 T) = 316 := by
  let s : Stream Axis := fun _ => A
  have ok : freeOrder A B s := fun _ => Or.inl rfl
  refine ⟨s,ok,?_⟩
  have h := unrestrictedWork T large s ok
  have g : run M stock0 7 s 0 T ≤ 158 := by
    apply Nat.le_of_not_gt
    intro over
    have r := (runSpec M stock0 7 s 0 T 159).mp over
    rcases r with r | ⟨_,r⟩
    · omega
    specialize r tokens
    have calcA : ∀ n, total s tokens n = 40*n := by
      intro n
      induction n with
      | zero => simp [total]
      | succ n ih => rw [total, ih, Nat.mul_succ]; rfl
    unfold stock at r
    rw [calcA] at r
    exact absurd r (by decide)
  have billA : ∀ n, total s work n = 2*n := by
    intro n
    induction n with
    | zero => simp [total]
    | succ n ih => rw [total, ih, Nat.mul_succ]; rfl
  rw [billA] at h ⊢
  omega

#print axioms Joint.rewardSharp
#print axioms unrestrictedWork
#print axioms achieved
end Example
end Joint


namespace Joint.Example
theorem thresholds :
    Fits (need M 7 (box A B) 148) stock0 ∧ ¬ Fits (need M 7 (box A B) 149) stock0 ∧
    Fits (need M 7 (peak A B) 194) stock0 ∧ ¬ Fits (need M 7 (peak A B) 195) stock0 := by
  refine ⟨?_, ?_, ?_, ?_⟩
  · intro i; cases i <;> decide
  · intro h; exact absurd (h Axis.work) (by decide)
  · intro i; cases i <;> decide
  · intro h; exact absurd (h Axis.work) (by decide)
#print axioms thresholds
end Joint.Example
