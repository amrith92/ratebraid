import Lean

namespace RatebraidFormal.Incident

/-- Credit is stored in units of time. A grant costs d. The initial
    balance may be any point up to the burst, so any subinterval works. -/
inductive Flow (cap d : Nat) : Nat → Nat → Nat → Prop where
  | start {balance : Nat} (small : balance ≤ cap*d) : Flow cap d balance 0 0
  | step {balance t n : Nat} (past : Flow cap d balance t n)
      (dt k : Nat) (pay : k*d ≤ min (cap*d) (balance + dt)) :
      Flow cap d (min (cap*d) (balance + dt) - k*d) (t+dt) (n+k)

theorem credit {cap d balance t n : Nat} (run : Flow cap d balance t n) :
    balance ≤ cap*d ∧ balance + n*d ≤ cap*d+t := by
  induction run with
  | start h => simp [h]
  | step _ dt k pay ih => rw [Nat.add_mul]; omega

def spacing (span capacity burst : Nat) :=
  1 + (span-1) / (capacity-burst+1)

theorem rounded {span capacity burst : Nat} (pos : 0 < span) :
    span ≤ (capacity-burst+1) * spacing span capacity burst := by
  have div := Nat.mod_add_div (span-1) (capacity-burst+1)
  have rem := Nat.mod_lt (span-1) (by omega : 0 < capacity-burst+1)
  unfold spacing
  rw [Nat.mul_add,Nat.mul_one]
  omega

/-- The 65th subsequent bin boundary is at most 65 widths away.
    Thus a half-open span of this length contains all outstanding charges. -/
theorem sustained {capacity burst span balance t n : Nat}
    (fits : burst ≤ capacity) (during : t < span)
    (run : Flow burst (spacing span capacity burst) balance t n) :
    n ≤ capacity := by
  have bounded := credit run
  have roundedUp := rounded (capacity:=capacity) (burst:=burst) (by omega : 0 < span)
  by_cases large : burst + (capacity-burst+1) ≤ n
  · have h := Nat.mul_le_mul_right (spacing span capacity burst) large
    rw [Nat.add_mul] at h
    omega
  · omega

theorem retention {t w : Nat} :
    (t/w + 65)*w ≤ t + 65*w := by
  have h := Nat.div_mul_le_self t w
  rw [Nat.add_mul]
  omega

/-- Unresolved samples are imputed in the direction least favorable
    to verified priority. The scores use counts on fixed denominators. -/
theorem labels {v a unknownV unknownA goodV goodA : Nat}
    (hv : goodV ≤ unknownV) (ha : goodA ≤ unknownA) :
    v ≤ v + goodV ∧ v + goodV ≤ v + unknownV ∧ a + goodA ≤ a + unknownA := by omega

theorem classify {verified blocked clean openWorst : Nat}
    (v : clean ≤ verified) (o : blocked ≤ openWorst)
    (separated : openWorst < clean) : blocked < verified := by omega

theorem withheld {unlocked floor previously grant : Nat}
    (valid : previously + floor ≤ unlocked)
    (ok : grant ≤ unlocked - floor - previously) :
    previously + grant + floor ≤ unlocked := by omega

/-- Unit credit left for open requests when the service bucket starts
    full. Clipping cannot create verified credit beyond its own bucket. -/
theorem opportunity {burst vburst period vbalance vb used : Nat}
    (v : Flow vburst period vbalance 0 used)
    (split : vburst + vb ≤ burst) (p : 0 < period) :
    used + vb ≤ burst := by
  have h := credit v
  have bound : used ≤ vburst := Nat.le_of_mul_le_mul_right (by omega : used*period ≤ vburst*period) p
  omega

/-- Logical accounting across a bounded handoff, before any counter wrap. -/
inductive Queue (cap : Nat) : Nat → Nat → Nat → Nat → Nat → Prop where
  | start : Queue cap 0 0 0 0 0
  | push {q n drop stale ready : Nat} (past : Queue cap q n drop stale ready)
      (room : q < cap) : Queue cap (q+1) (n+1) drop stale ready
  | full {q n drop stale ready : Nat} (past : Queue cap q n drop stale ready)
      (noRoom : q = cap) : Queue cap q (n+1) (drop+1) stale ready
  | drain {q n drop stale ready : Nat} (past : Queue cap q n drop stale ready)
      (old fresh : Nat) (ok : old + fresh ≤ q) :
      Queue cap (q-(old+fresh)) n drop (stale+old) (ready+fresh)

theorem accounting {cap q n drop stale ready : Nat} (h : Queue cap q n drop stale ready) :
    q ≤ cap ∧ q+drop+stale+ready = n := by
  induction h <;> omega

theorem commit {cap q n drop stale ready paid : Nat} (h : Queue cap q n drop stale ready)
    (ok : paid ≤ ready) : paid + stale + drop ≤ n := by
  have := accounting h
  omega
end RatebraidFormal.Incident
#print axioms RatebraidFormal.Incident.credit
#print axioms RatebraidFormal.Incident.rounded
#print axioms RatebraidFormal.Incident.sustained
#print axioms RatebraidFormal.Incident.retention
#print axioms RatebraidFormal.Incident.labels
#print axioms RatebraidFormal.Incident.classify
#print axioms RatebraidFormal.Incident.withheld
#print axioms RatebraidFormal.Incident.opportunity
#print axioms RatebraidFormal.Incident.accounting
#print axioms RatebraidFormal.Incident.commit
