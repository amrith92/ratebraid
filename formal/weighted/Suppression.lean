import Hybrid

/- One long-lived home/donor route. Ticks use elapsed monotonic time.
   A fresh miss can spend one skip credit. A pending pull is never fresh.
   The denial timestamp is the probe start, not the arrival of the reply. -/
namespace Suppression
open Weighted
variable {B : Type}

/-- A hint must be recent and every recorded deficit must recur. -/
def Skip (old gap : B → Nat) (start now age left : Nat) : Prop :=
  left > 0 ∧ now < start + age ∧ Fits gap old

theorem expiry {old gap : B → Nat} {start now age left : Nat}
    (expired : start + age ≤ now ∨ left = 0) : ¬Skip old gap start now age left := by
  unfold Skip
  omega

/-- If peer supply only shrinks, a suppressed request could not have
    been funded. Releases, grants and incoming transfers can break this
    premise, which is why both recovery limits are necessary. -/
theorem futile {x y old gap : B → Nat} {start now age left : Nat}
    (refused : ¬Fits x old) (noGrowth : Fits x y)
    (skip : Skip old gap start now age left) : ¬Fits y gap := by
  intro fits
  exact refused (fun b => Nat.le_trans (skip.2.2 b) (Nat.le_trans (fits b) (noGrowth b)))

/-- The hint never creates a financial transition. The full local check
    has already failed when the durable decline is chosen. -/
theorem skipAtomic {s : State B} {localFree w : B → Nat}
    [Decidable (Fits localFree w)] (before : Reachable s)
    (miss : ∃ i, localFree i < w i) :
    attempt s localFree w = s ∧ Safe (attempt s localFree w) := by
  rw [declineAtomic s localFree w miss]
  exact ⟨rfl, conservation before⟩

inductive History : State B → Prop
  | start {s} (ready : Reachable s) : History s
  | ordinary {s t} (past : History s) (step : Step s t) : History t
  | suppress {s} (past : History s) (x w : B → Nat) [Decidable (Fits x w)]
      (miss : ∃ i, x i < w i) : History (attempt s x w)

theorem conserved {s : State B} (history : History s) : Safe s := by
  induction history with
  | start ready => exact conservation ready
  | ordinary _ step ih => exact preserves ih step
  | suppress _ x w miss ih => rw [declineAtomic _ x w miss]; exact ih

/- A route starts cold. A probe invalidates the prior generation even if
   its RPC fails. Only the newest original request can publish a denial.
   A skipped miss cannot refresh either the deadline or the counter. -/
structure Gate where
  generation : Nat
  started : Nat
  left : Nat
  waiting : Bool

def launch (g : Gate) (now : Nat) : Gate := ⟨g.generation+1, now, 0, true⟩
def reject (g : Gate) (ticket k : Nat) : Gate :=
  if g.waiting && ticket == g.generation then { g with left := k, waiting := false } else g

theorem stale (g : Gate) (ticket k : Nat) (late : ticket ≠ g.generation) :
    reject g ticket k = g := by simp [reject, late]

theorem once (g : Gate) (ticket k : Nat) :
    reject (reject g ticket k) ticket k = reject g ticket k := by
  unfold reject
  split <;> simp_all

theorem startPreserved (g : Gate) (ticket k : Nat) :
    (reject g ticket k).started = g.started := by unfold reject; split <;> rfl

/-- Count all suppressions before the next fresh probe. Clears model
    restart, a positive response or invalidation. Unrelated local work
    and durable replays do not spend skip credits. -/
inductive Quiet (start age : Nat) : Nat → List Nat → Prop
  | done (left) : Quiet start age left []
  | skip {left now times} (recent : now < start + age)
      (tail : Quiet start age left times) : Quiet start age (left+1) (now::times)
  | clear {smaller left times} (drops : smaller ≤ left)
      (tail : Quiet start age smaller times) : Quiet start age left times

theorem recovery {start age left times} (run : Quiet start age left times) :
    times.length ≤ left ∧ ∀ t ∈ times, t < start + age := by
  induction run with
  | done => simp
  | skip recent _ ih =>
    simp only [List.length_cons, List.mem_cons]
    exact ⟨by omega, fun _ h => h.elim (by rintro rfl; exact recent) (ih.2 _)⟩
  | clear drops _ ih => exact ⟨Nat.le_trans ih.1 drops, ih.2⟩

theorem tight (start age k : Nat) (positive : 0 < age) :
    Quiet start age k (List.replicate k (start+age-1)) := by
  induction k with
  | zero => exact .done 0
  | succ n ih => rw [List.replicate_succ]; exact .skip (by omega) ih

/-- The first opportunity at/after expiry cannot be skipped by the old
    hint. A successful RPC and local commit cost at most latency. -/
theorem byTime {start recovered age interval latency arrival finish : Nat}
    (old : start ≤ recovered)
    (arrivalWindow : recovered + age ≤ arrival ∧ arrival ≤ recovered + age + interval)
    (responds : finish ≤ arrival + latency) :
    start + age ≤ arrival ∧ finish ≤ recovered + age + interval + latency := by omega

/-- After recovery, with unchanged stock through a reliable funding
    round-trip, a fixed affordable job is served on the next probe.
    Either a previous fresh attempt already probed, or at most k skips
    precede this probe. No guarantee of arrival or transport liveness. -/
theorem nextFundable {start age k times} {home donor w : B → Nat}
    (before : Quiet start age k times)
    (available : Fits (add home donor) w) :
    times.length + 1 ≤ k + 1 ∧ Fits donor (Hybrid.gap home w) ∧
    Fits (add home (Hybrid.gap home w)) w := by
  have ok := (Hybrid.fundable home donor w).mpr available
  exact ⟨Nat.succ_le_succ (recovery before).1, ok,
    (Hybrid.funded home donor w _ (fun _ => Nat.le_refl _) ok).1⟩

/-- Exact coordination in a single serial, homogeneous denial run
    without expiry, restart, extra RPCs or stock changes. Indices are
    total fresh misses, peer calls, and remaining credits. -/
inductive Exhausted (k : Nat) : Nat → Nat → Nat → Prop
  | cold : Exhausted k 0 0 0
  | deny {n c} (past : Exhausted k n c 0) : Exhausted k (n+1) (c+1) k
  | skip {n c left} (past : Exhausted k n c (left+1)) : Exhausted k (n+1) c left

theorem exactCalls {k n c left} (run : Exhausted k n c left) :
    n + left = c*(k+1) ∧ left ≤ k ∧ c = (n+k)/(k+1) := by
  have inv : n + left = c*(k+1) ∧ left ≤ k := by
    induction run with
    | cold => simp
    | deny _ ih => rw [Nat.succ_mul]; omega
    | skip _ ih => omega
  refine ⟨inv.1, inv.2, Nat.le_antisymm ?_ ?_⟩
  · apply (Nat.le_div_iff_mul_le (by omega : 0 < k+1)).mpr
    omega
  · apply Nat.le_of_lt_succ
    apply (Nat.div_lt_iff_lt_mul (by omega : 0 < k+1)).mpr
    rw [Nat.succ_mul]
    omega

/- After donor recovery, consider the prefix before the next fresh
   launch. Outstanding denials can still land, but only one generation
   may arm the window. The potential includes its unused future credits. -/
def potential (k : Nat) (g : Gate) := if g.waiting then k else g.left

inductive Prefix (age k : Nat) : Gate → List Nat → Prop
  | stop (g) : Prefix age k g []
  | delayed {g ticket times}
      (tail : Prefix age k (reject g ticket k) times) : Prefix age k g times
  | suppress {g now times} (armed : g.waiting = false) (positive : 0 < g.left)
      (recent : now < g.started + age)
      (tail : Prefix age k {g with left := g.left - 1} times) :
      Prefix age k g (now :: times)

theorem noRearm {age k g times} (run : Prefix age k g times) :
    times.length ≤ potential k g ∧ ∀ t ∈ times, t < g.started + age := by
  induction run with
  | stop => simp
  | @delayed g ticket times _ ih =>
    rw [startPreserved] at ih
    have h : potential k (reject g ticket k) = potential k g := by
      unfold reject
      split
      · rename_i yes
        simp at yes
        simp [potential, yes.1]
      · rfl
    rw [h] at ih
    exact ih
  | suppress armed positive recent _ ih =>
    simp only [potential, armed, Bool.false_eq_true, if_false, List.length_cons, List.mem_cons] at *
    exact ⟨by omega, fun _ h => h.elim (by rintro rfl; exact recent) (ih.2 _)⟩

theorem boundedAfterRecovery {age k start recovered g times}
    (existing : start ≤ recovered) (run : Prefix age k (launch g start) times) :
    times.length ≤ k ∧ ∀ t ∈ times, t < recovered + age := by
  obtain ⟨h, late⟩ := noRearm run
  simp only [potential, launch, if_true] at h late
  exact ⟨h, fun t ht => by have := late t ht; omega⟩

#print axioms noRearm
#print axioms boundedAfterRecovery
#print axioms expiry
#print axioms futile
#print axioms skipAtomic
#print axioms conserved
#print axioms stale
#print axioms once
#print axioms startPreserved
#print axioms recovery
#print axioms tight
#print axioms byTime
#print axioms nextFundable
#print axioms exactCalls
end Suppression
