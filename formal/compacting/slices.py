"""Inductive obligations for an arbitrary live debit under one stripe lock.

Time is measured in billionths of a nano-permit. Every projected Bloom
membership bit represents the conjunction of the key's three bits. OR-only
insertion preserves a true conjunction. Aliases may set it at any time.
"""
from solver import solve

def verify(label, body, want="unsat"):
    got = solve("(set-logic QF_LIA)\n"+body+"\n(check-sat)\n")
    print(label, got)
    if got != want:
        raise AssertionError((label, got, want))

def ints(names):
    return "".join(f"(declare-const {k} Int)\n" for k in names.split())

ONE = 10**18
for slices in (1, 2, 4, 8):
    n = slices + 1
    width = ONE // slices
    # A bank opens at a spill. Subsequent writes are strictly before
    # open + width. The next start is no earlier than open + width.
    # Prove the candidate for reuse has expired even at the earliest tie.
    clocks = ints("opened last now") + f"""
(assert (and (<= 0 opened last) (< last (+ opened {width}))))
(assert (>= now (+ opened (* {n} {width}))))
(assert (> (+ last {ONE}) now))
"""
    verify(f"reuse-{n}", clocks)
    verify(f"one-bank-short-{n}", clocks.replace(f"(* {n} ", f"(* {n-1} "), "sat")
    # Newest first. If a live witness is at i, all earlier tests must be
    # live and the first positive test supplies at least its true deadline.
    base = ints("now debt origin " + " ".join(f"d{i}" for i in range(n)))
    base += "".join(f"(declare-const m{i} Bool)\n" for i in range(n))
    base += "(assert (<= 0 origin now)) (assert (> debt now))\n"
    base += "(assert (>= " + " ".join(f"d{i}" for i in range(n)) + " 0))\n"
    def covered(ds, bits):
        return "(or " + " ".join(f"(and {b} (>= {d} debt))" for d,b in zip(ds,bits)) + ")"
    ds = [f"d{i}" for i in range(n)]
    bits = [f"m{i}" for i in range(n)]
    base += f"(assert {covered(ds,bits)})\n"
    answer = "0"
    for d,b in reversed(list(zip(ds,bits))):
        answer = f"(ite (<= {d} now) 0 (ite {b} {d} {answer}))"
    verify(f"lookup-{n}", base+f"(assert (< {answer} debt))")
    # Spill to the newest bank or rotate. 'fresh' includes arbitrary aliases.
    # Verify preservation of the old witness and insertion of the new key.
    for rotate in (False,True):
        pre = base+f"(assert (<= d0 (+ now {ONE})))\n"
        if rotate:
            pre += f"(assert (<= d{n-1} now))\n"
        newd = [f"(+ now {ONE})"] + (ds[:-1] if rotate else ds[1:])
        newm = (["fresh"]+bits[:-1] if rotate else ["(or fresh m0)"]+bits[1:])
        pre += "(declare-const fresh Bool)\n"
        order = "(>= "+" ".join(newd)+" 0)"
        verify(f"retain-{n}-{rotate}", pre+f"(assert (not (and {order} {covered(newd,newm)})))")
        verify(f"insert-{n}-{rotate}", pre+f"(assert fresh) (assert (not {covered(newd,newm).replace('debt',f'(+ now {ONE})')}))")
        if rotate:
            verify(f"premature-clear-{n}", pre.replace(f"(assert (<= d{n-1} now))","")
                   +f"(assert (not {covered(newd,newm)}))", "sat")
    # Whole-unit translation clips expired deadlines to zero and preserves
    # residues at equality, equivalent to saturated subtraction.
    shifted = [f"(ite (< {d} origin) 0 (- {d} origin))" for d in ds]
    check = covered(shifted,bits).replace("debt","(- debt origin)")
    verify(f"rebase-{n}", base+f"(assert (not (and (>= {' '.join(shifted)} 0) {check})))")

# The staged root defines one decision. Balances are in units of whole
# permits scaled by ONE. The account's represented deadline can be late.
src = ints("s t cs ct rs rt due repr now")+f"""
(assert (and (<= 0 s cs) (<= 0 t ct) (>= rs 0) (>= rt 0) (>= now 0)
             (or (<= due now) (>= repr due))))
(define-fun S () Int (ite (< (+ s rs) cs) (+ s rs) cs))
(define-fun T () Int (ite (< (+ t rt) ct) (+ t rt) ct))
(define-fun win () Bool (and (>= S {ONE}) (>= T {ONE}) (<= repr now)))
(define-fun debit () Int (ite win {ONE} 0))
(define-fun postS () Int (- S debit))
(define-fun postT () Int (- T debit))
(define-fun postA () Int (ite win (+ now {ONE}) due))
"""
verify("conserve-three",src+"""(assert (or (< postS 0) (< postT 0) (> (+ postS debit) (+ s rs))
 (> (+ postT debit) (+ t rt)) (and win (> due now))))""")
atomic = f"""(assert (not (ite win (and (= (- S postS) {ONE}) (= (- T postT) {ONE})
 (= postA (+ now {ONE}))) (and (= postS S) (= postT T) (= postA due)))))"""
verify("all-or-none",src+atomic)
verify("partial-debit",src.replace("(- T debit)","T")+atomic,"sat")
verify("early-account",src.replace("(<= repr now)","true")+"(assert (and win (> due now)))","sat")
