import Std

/- Deadlines are integer subunits including the Java fractional residue.
   The first matching bank in newest-first order supplies the estimate.
   The ring controller and hashed bit operations are modeled separately. -/
namespace Overflow

structure Entry where
  due : Nat
  hit : Bool

def lookup (now : Nat) : List Entry → Nat
  | [] => 0
  | b :: bs =>
    if b.due ≤ now then 0
    else if b.hit then b.due else lookup now bs

theorem liveLookup (now debt : Nat) (live : now < debt)
    (banks : List Entry)
    (sorted : banks.Pairwise (fun x y => y.due ≤ x.due))
    (witness : ∃ b ∈ banks, b.hit = true ∧ debt ≤ b.due) :
    debt ≤ lookup now banks := by
  induction banks with
  | nil => simp at witness
  | cons b tail ih =>
    obtain ⟨top, rest⟩ := List.pairwise_cons.mp sorted
    obtain ⟨x, hx, hit, cover⟩ := witness
    rcases List.mem_cons.mp hx with eq | mem
    · subst x
      have late : ¬ b.due ≤ now := by omega
      simp [lookup, late, hit, cover]
    · have upper := top x mem
      have late : ¬ b.due ≤ now := by omega
      have lower := ih rest ⟨x, mem, hit, cover⟩
      simp only [lookup, if_neg late]
      split <;> omega

theorem safeReuse (first last now width period : Nat)
    (within : last < first + width)
    (elapsed : first + width + period ≤ now) :
    last + period < now := by omega

theorem rebaseLive (origin now due : Nat)
    (past : origin ≤ now) (live : now < due) :
    now - origin < due - origin ∧ due - origin + origin = due := by omega

def decide (now estimate service tenant cost : Nat) : Nat × Nat × Nat :=
  if estimate ≤ now ∧ cost ≤ service ∧ cost ≤ tenant
    then (service - cost, tenant - cost, cost)
    else (service, tenant, 0)

theorem conservativeAtomic (now debt estimate service tenant cost : Nat)
    (covered : now < debt → debt ≤ estimate) :
    let out := decide now estimate service tenant cost
    (out = (service, tenant, 0)) ∨
    (debt ≤ now ∧ out.1 + cost = service ∧ out.2.1 + cost = tenant ∧ out.2.2 = cost) := by
  simp only [decide]
  split
  · rename_i h
    exact Or.inr ⟨by omega, Nat.sub_add_cancel h.2.1, Nat.sub_add_cancel h.2.2, rfl⟩
  · exact Or.inl rfl

#print axioms liveLookup
#print axioms safeReuse
#print axioms rebaseLive
#print axioms conservativeAtomic
end Overflow
