"""Inductive one-key projection over logical time. Check the negations with Z3."""
from solver import solve
if not __debug__: raise RuntimeError("assertions required")
def check(name,src,want='unsat'):
    got=solve(src+'\n(check-sat)\n')
    print(name,got)
    assert got==want
def pre(iv,bv):
    return '(set-logic QF_LIA)\n'+''.join('(declare-const '+i+' Int)\n' for i in iv.split())+''.join('(declare-const '+i+' Bool)\n' for i in bv.split())
# true = actual next eligible time of a fixed key, path = ordinary conservative
# coverage (private, tag or fallback); owner is exact and disjoint when active.
s=pre('now paid ordinary side period otherDeadline','own target wants root sibling available')+"""
(assert (and (>= now 0) (> period 0) (>= paid 0) (>= ordinary 0) (>= side 0)))
(assert (ite own (= side paid) (or (<= paid now) (>= ordinary paid))))
(define-fun visible () Int (ite own side ordinary))
(define-fun grant () Bool (and root sibling (or (not target) (<= visible now))))
(define-fun newDebt () Int (+ now period))
(define-fun mine () Bool (and target grant))
(define-fun useSide () Bool (and mine wants available))
; A displaced owner was expired. It can lose stale ordinary coverage.
(define-fun evict () Bool (and (not target) grant own wants (<= side now)))
(define-fun held () Bool (ite mine useSide (and own (not evict))))
(define-fun side2 () Int (ite useSide newDebt side))
(define-fun paid2 () Int (ite mine newDebt paid))
; Coalescing, compaction and expiry preserve all still-live ordinary covers.
(assert (or (<= ordinary now) (>= otherDeadline ordinary)))
(define-fun ordinary2 () Int (ite (and mine (not useSide)) newDebt otherDeadline))
(define-fun visible2 () Int (ite held side2 ordinary2))
"""
check('no_early_grant',s+'(assert (and mine (> paid now)))')
check('inductive_live_coverage',s+'(assert (and (> paid2 now) (< visible2 paid2)))')
check('preserve_exclusive_exact',s+'(assert (and held (distinct side2 paid2)))')
check('denial_has_no_debit',s+'(assert (and (not grant) (or (distinct paid paid2) (distinct own held))))')
check('live_owner_eviction_mutant',s.replace('own wants (<= side now)','own wants')+'(assert (and (> paid2 now) (< visible2 paid2)))','sat')
check('hint_bypass_mutant',s.replace('(<= visible now)','(or wants (<= visible now))')+'(assert (and mine (> paid now)))','sat')
# Independent token budget at the linearisation point. Quantities are balances
# after prior debit. elapsed*rate is represented by arbitrary nonnegative credit.
t=pre('b cap credit cost','otherEligible')+"""
(assert (and (<= 0 b cap) (>= credit 0) (> cost 0)))
(define-fun refill () Int (ite (> (+ b credit) cap) cap (+ b credit)))
(define-fun allow () Bool (and otherEligible (>= refill cost)))
(define-fun out () Int (ite allow (- refill cost) refill))
"""
check('balance_conservation',t+'(assert (or (< out 0) (> out cap) (> (+ out (ite allow cost 0)) (+ b credit)) (and (not allow) (distinct out refill))))')
check('partial_charge_mutant',t.replace('(ite allow (- refill cost)','(ite (>= refill cost) (- refill cost)')+'(assert (and (not allow) (distinct out refill)))','sat')
u=pre('ticks mark shift origin time fraction','')+"""
(assert (and (<= 0 ticks) (< ticks 4398046511104) (<= 0 mark 63) (>= shift 0)))
(define-fun packed () Int (+ (* mark 4398046511104) ticks))
(define-fun moved () Int (ite (>= ticks shift) (- ticks shift) 0))
"""
check('witness_time_separate',u+'(assert (or (>= packed 281474976710656) (distinct (mod packed 4398046511104) ticks) (distinct (div packed 4398046511104) mark)))')
check('slide_preserves_live',u+'(assert (and (> ticks shift) (distinct (+ moved shift) ticks)))')
check('round_up',u+'''(assert (and (<= 0 fraction 999999999)
 (or (< (* 3906250 (div (+ fraction 3906249) 3906250)) fraction)
     (>= (* 3906250 (div (+ fraction 3906249) 3906250)) (+ fraction 3906250)))))''')
check('mark_only_on_mismatch',"""(set-logic QF_UFBV)
(declare-const k (_ BitVec 64))(declare-const q (_ BitVec 64))
(declare-fun hash ((_ BitVec 64)) (_ BitVec 64))
(assert (and (= k q) (distinct ((_ extract 63 58) (hash k)) ((_ extract 63 58) (hash q)))))""")

# The local-clock variant may retire an expired owner when a hint is
# recorded during prepare, including on a refused request. Recheck the
# same one-key projection for this distinct transition.
pending = s.replace('(declare-const own Bool)', '(declare-const hint Bool)(declare-const own Bool)').replace(
    '(and (not target) grant own wants (<= side now))',
    '(and own (<= side now) (or hint (and (not target) grant wants)))')
check('pending_preserves_live_coverage',pending+'(assert (and (> paid2 now) (< visible2 paid2)))')
check('pending_preserves_owner',pending+'(assert (and held (distinct side2 paid2)))')
check('pending_refusal_no_live_debit',pending+"""
(assert (and (not grant)
 (or (distinct paid paid2) (and (> paid now) (distinct held own)))))""")
check('pending_evict_live_mutant',pending.replace('(and own (<= side now) (or hint','(and own (or hint')
      +'(assert (and hint (not grant) (> paid2 now) (< visible2 paid2)))','sat')
