"""Combined retry scan. Seek counterexamples for an arbitrary occupied lane."""
from solver import solve

def check(name, spec, want="unsat"):
    result = solve(spec+"\n(check-sat)\n")
    print(name, result)
    if result != want:
        raise ValueError(name)

# Each whole unit has 10^9 subunits. All integers are mathematical here.
# A translation clips expired lanes at zero and clears the lower bound.
setup = """(set-logic QF_LIA)
(declare-const due Int) (declare-const part Int)
(declare-const now Int) (declare-const rem Int)
(declare-const bound Int) (declare-const inserted Int)
(declare-const delta Int) (declare-const epoch Int)
(assert (and (<= 0 bound due) (< due 17179869184)
 (<= 0 part 999999999) (<= 0 rem 999999999) (<= 0 epoch now)
 (<= 0 inserted 17179869183) (>= delta 0)))
(declare-const fine Bool)
(define-fun rounded ((d Int)) Int (ite fine (* 262144 (div d 262144)) (* 268435456 (div d 268435456))))
(define-fun live () Bool (> (+ (* (+ epoch due) 1000000000) part)
                            (+ (* now 1000000000) rem)))
(define-fun shifted () Int (ite (>= due delta) (- due delta) 0))
"""
for name, bad in [
    ("first_or_rescan", "(> (rounded due) due)"),
    ("new_lane", "(let ((v (rounded (ite (< inserted bound) inserted bound)))) (or (> v due) (> v inserted)))"),
    ("renew_or_keep", "(> bound (ite (< due inserted) inserted due))"),
    ("reset_after_slide", "(> 0 shifted)"),
    ("skip_preserves_all_live_lanes", "(and (< (- now epoch) bound) (not live))")
]:
    check(name,setup+"(assert "+bad+")")
check("equality_mutant",setup+"(assert (and (<= (- now epoch) bound) (not live)))","sat")
check("stale_epoch_mutant",setup+"(assert (and (> bound shifted) (> bound 0)))","sat")

# Decoding one directory ID per block traverses the same logical lanes.
check("block_and_lane", """(set-logic QF_LIA)
(declare-const j Int) (declare-const k Int) (declare-const n Int)
(assert (and (<= 0 j) (< j n) (<= n 128) (= (mod j 16) 0)
 (<= 0 k 15) (< (+ j k) n)))
(assert (or (distinct (div (+ j k) 16) (div j 16))
            (distinct (mod (+ j k) 16) k) (>= (div j 16) 8)))""")
# Both a full owner and a hint require a previous observation for their
# group. A sticky bucket flag can add scans, but no new successful matches.
check("owner_and_hint_gate", """(set-logic QF_BV)
(declare-const mask (_ BitVec 8))
(declare-const group (_ BitVec 32)) (declare-const other (_ BitVec 32))
(declare-const owned Bool) (declare-const hint Bool)
(define-fun seen ((g (_ BitVec 32))) Bool
 (distinct #x00 (bvand mask (bvshl #x01 (bvand #x07 ((_ extract 7 0) g))))))
(assert (=> (or owned hint) (seen group)))
(define-fun eligible () Bool (and (= group other) (or owned hint)))
(assert (distinct (and (seen other) eligible) (and (distinct mask #x00) eligible)))""")
# The layout multiplier is always odd. The lowest set bit recovers
# the power-of-two bucket count from the physical array length.
for b in [1<<i for i in range(17)]:
    for words in (5,7,9):
        if (b*words & -(b*words)) != b:
            raise ValueError((b,words))
print("all 51 directory geometries passed")
