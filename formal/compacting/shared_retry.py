"""SMT checks of the directory equations used by the prototype, under stripe lock."""
from solver import solve

def check(label, text):
    result = solve(text + "\n(check-sat)\n")
    print(label, result)
    if result != "unsat":
        raise ValueError(label)

check("no header alias, upper or lower overflow, or address carry", """
(set-logic QF_LIA)
(declare-const b Int)
(declare-const i Int)
(assert (and (<= 1 b 65536) (<= 0 i) (< i (* 8 b))))
(define-fun low () Int (+ b (div i 2)))
(define-fun high () Int (+ (* 5 b) (div i 4)))
(assert (not (and (<= b low) (< low (* 5 b)) (<= (* 5 b) high) (< high (* 7 b))
                  (< (* 9 b) 2147483648))))""")
for width in (16, 24):
    for i in range(4):
        # A quartet spans two 32-bit low words and an optional high word.
        spec = """(set-logic QF_BV)
(declare-const x (_ BitVec 32))
(declare-const a (_ BitVec 32))
(declare-const b (_ BitVec 32))
(declare-const h (_ BitVec 32))
"""
        def val(n): return f"(_ bv{n} 32)"
        def get(word, offset, bits):
            return f"(bvand (bvlshr {word} {val(offset)}) {val(2**bits-1)})"
        def put(word, offset, bits, x):
            return f"(bvor (bvand {word} (bvnot {val((2**bits-1)<<offset)})) (bvshl {x} {val(offset)}))"
        spec += f"(assert (bvult x {val(1<<width)}))\n"
        old = ["a","b","h"]
        new = old.copy()
        new[i//2] = put(old[i//2], 16*(i%2), 16, get("x",0,16))
        if width == 24:
            new[2] = put("h", 8*i, 8, "(bvlshr x (_ bv16 32))")
        def read(words,j):
            lo = get(words[j//2],16*(j%2),16)
            if width == 16: return lo
            hi = get(words[2],8*j,8)
            return f"(bvor {lo} (bvshl {hi} (_ bv16 32)))"
        errors = [f"(distinct {read(new,j)} {'x' if i==j else read(old,j)})" for j in range(4)]
        check(f"roundtrip and neighbor preservation {width} bit ID lane {i}",spec+"(assert (or "+" ".join(errors)+"))")
