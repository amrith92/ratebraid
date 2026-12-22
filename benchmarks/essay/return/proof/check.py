"""Small arithmetic and transition obligations. No model of scheduling or Java bytecode."""
from solver import solve
from pathlib import Path

def check(name, script, expected='unsat'):
    src='(set-logic QF_LIA)\n'+script+'\n(check-sat)\n'
    result=solve(src)
    assert result==expected,(name,result)
    print(name,result)

epoch="""
(declare-const paid Int)
(declare-const now Int)
(define-fun period () Int 256000000000)
(assert (and (<= 0 paid) (<= paid now) (< now (+ paid period))))
(define-fun old () Int (div paid period))
(define-fun cur () Int (div now period))
"""
check('two-windows',epoch+'(assert (and (distinct old cur) (distinct old (- cur 1))))')
check('one-window-counterexample',epoch+'(assert (distinct old cur))','sat')
# One tracked exact slot. A hint can change independently of the outstanding debt.
side="""
(declare-const now Int)
(declare-const owner Int)
(declare-const due Int)
(declare-const key Int)
(declare-const tagLive Bool)
(declare-const otherBlocked Bool)
(declare-const hint Bool)
(define-fun active () Bool (< now due))
(define-fun approved () Bool (not (or (and active (= key owner)) tagLive otherBlocked)))
(define-fun promote () Bool (and approved hint (not active)))
(define-fun newOwner () Int (ite promote key owner))
(define-fun newDue () Int (ite promote (+ now 256000000000) due))
"""
check('live-exact-preserved',side+'(assert (and active (or (distinct owner newOwner) (distinct due newDue) (and (= key owner) approved))))')
check('hint-cannot-override-tag',side+'(assert (and hint tagLive approved))')
check('new-owner-covered',side+'(assert (and promote (or (distinct key newOwner) (<= newDue now))))')
check('denial-cannot-promote',side+'(assert (and (not approved) promote))')
# A serialised three-way transaction within one supplied instant.
budget="""
(declare-const a Int)
(declare-const w Int)
(declare-const s Int)
(assert (and (<= 0 a) (<= 0 w) (<= 0 s)))
(define-fun debit () Int (ite (and (> a 0) (> w 0) (> s 0)) 1 0))
"""
for b in 'aws':
    budget+=f'(define-fun {b}2 () Int (- {b} debit))\n'
check('joint-step',budget+'''(assert (or (< a2 0) (< w2 0) (< s2 0)
    (distinct (- a a2) (- s s2)) (distinct (- a a2) (- w w2))
    (and (= debit 0) (or (distinct a a2) (distinct w w2) (distinct s s2)))))''')
# A unique copy of one tracked debt. For owner renewal, exclusion of a second live
# copy is an explicit precondition. A conservative tag alias can still be active.
owner="""
(declare-const own Bool)
(declare-const slotLive Bool)
(declare-const elsewhereLive Bool)
(declare-const hit Bool)
(declare-const blocked Bool)
(declare-const hint Bool)
(assert (=> own (not elsewhereLive)))
(assert (=> elsewhereLive hit))
(define-fun allowed () Bool (and (not blocked) (not (ite own slotLive hit))))
(define-fun writeSlot () Bool (and allowed (or own (and hint (not slotLive)))))
(define-fun writeOther () Bool (and allowed (not writeSlot)))
"""
check('owner-no-repeat',owner+'(assert (and allowed (or (and own slotLive) elsewhereLive)))')
check('owner-no-overwrite',owner+'(assert (and writeSlot slotLive))')
check('owner-exclusive-renewal',owner+'(assert (and own writeOther))')
check('owner-assumption-needed',owner.replace('(assert (=> own (not elsewhereLive)))','')+
      '(assert (and own allowed elsewhereLive))','sat')
