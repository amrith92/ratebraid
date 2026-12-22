"""Emit standalone SMT-LIB2 obligations. Check with libz3 or the z3 command."""
import ctypes as C,ctypes.util,shutil,subprocess
from pathlib import Path
def solve(script):
 if shutil.which('z3'):return subprocess.check_output(['z3','-in'],input=script,text=True).strip()
 z=C.CDLL(ctypes.util.find_library('z3'))
 def fn(name,ret,*a):
  f=getattr(z,'Z3_'+name); f.restype=ret;f.argtypes=a;return f
 P=C.c_void_p;S=C.c_char_p
 cfg=fn('mk_config',P)();ctx=fn('mk_context',P,P)(cfg)
 result=fn('eval_smtlib2_string',S,P,S)(ctx,script.encode()).decode().strip()
 fn('del_context',None,P)(ctx);fn('del_config',None,P)(cfg)
 return result
v="O H R L J D S B U V n p t a b f g m w x y".split()
start='(set-logic QF_LIA)\n'+''.join('(declare-const '+k+' Int)\n' for k in v)
def check(label,statement,want='unsat'):
 script=start+'(assert '+statement+')\n(check-sat)\n'
 Path(__file__).with_name(label+'.smt2').write_text(script)
 result=solve(script);print(label,result)
 assert result==want
# Per-key and root conservation for one step, including a failed placement.
# D is the key's exact due time, f is the root capacity after clipped refill.
s='''(and (<= 0 O B) (>= R 0) (> p 0) (<= 0 m 1) (<= 0 w 1)
 (= f (ite (> (+ O R) B) B (+ O R)))
 (= J (ite (and (>= f 1) (>= t D) (= m 1) (= w 1)) 1 0))
 (= V (- f J)) (= L (ite (= J 1) (+ t p) D)))'''
check('conservation',f'(and {s} (or (< V 0) (> V B) (> (+ V J) (+ O R)) (and (= J 1) (< t D))))')
check('atomic',f'(and {s} (or (and (= J 0) (or (distinct V f) (distinct L D))) (and (= J 1) (or (distinct (+ V 1) f) (distinct L (+ t p)) (distinct w 1) (distinct m 1)))))')
# At a given quotient & probe the offset is the same. Equality of slots
# implies equality of remainders, hence of the unstriped permuted key.
check('injective','(and (<= 0 a) (< a m) (<= 0 b) (< b m) (<= 0 p) (< p m) (= (ite (>= (+ a p) m) (- (+ a p) m) (+ a p)) (ite (>= (+ b p) m) (- (+ b p) m) (+ b p))) (distinct a b))')
check('next','(and (<= 0 a) (< a m) (<= 1 p) (< p m) (= x (ite (>= a (- m p)) (- a (- m p)) (+ a p))) (or (< x 0) (>= x m) (and (distinct x (+ a p)) (distinct (+ x m) (+ a p)))))')
# x is absolute admission tick. Even with maximum residual time, an
# entry older than 16000 ticks cannot be live. Retained stamps fit.
check('slide','(and (<= x t) (= a (- t 16000)) (>= x a) (= b (+ 1 (- x a))) (or (< b 1) (> b 32767) (distinct (+ a b -1) x)))')
start=start.replace('QF_LIA','QF_NIA')
check('safe_retire','(and (> p 0) (<= 0 f) (< f p) (<= 0 g) (<= 1 L (* 16000 p)) (< x (- t 16000)) (> (+ (* x p) f L) (+ (* t p) g)))')
check('ns_offset','(and (<= 0 f) (< f p) (<= 0 g) (< g p) (> p 0) (= a (+ (* x p) f)) (= b (+ (* t p) g)) (distinct (- (+ a L) b) (+ L (* (- x t) p) (- f g))))')
check('fixed_ceiling','(and (> p 0) (>= t 0) (= L (+ 1 (div 999999999999999999 p))) (>= t L) (< (* t p) 1000000000000000000))')
start=start.replace('QF_NIA','QF_LIA')
check('preserve_live','(and (< t D) (= x (ite (and (= J 1) (<= D t)) L D)) (distinct x D))')
check('no_alias_write','(and (= J 1) (=> (= J 1) (or (= a b) (distinct x y))) (distinct a b) (= x y))')
check('bad_reservation','(and (= J 1) (distinct a b) (= x y))','sat')
check('bad_early','(and (< t D) (>= (+ t 1) D))','sat')
start='''(set-logic QF_BV)
(declare-const x (_ BitVec 64))
(declare-const y (_ BitVec 64))
(define-fun xor33 ((v (_ BitVec 64))) (_ BitVec 64) (bvxor v (bvlshr v (_ bv33 64))))
'''
check('xor_inverse','(distinct (xor33 (xor33 x)) x)')
for n in [0xff51afd7ed558ccd,0xc4ceb9fe1a85ec53]:
 check('odd_inverse_'+hex(n),f'(distinct (bvmul (bvmul x (_ bv{n} 64)) (_ bv{pow(n,-1,1<<64)} 64)) x)')
for b in range(33,49):
 check('pack_'+str(b),f'(and (bvult x (_ bv{1<<b} 64)) (bvult y (_ bv{1<<(49-b)} 64)) (let ((id (bvlshr (bvshl (bvor x (bvshl y (_ bv{b} 64))) (_ bv15 64)) (_ bv15 64)))) (or (distinct x (bvand id (_ bv{(1<<b)-1} 64))) (distinct y (bvlshr id (_ bv{b} 64))))))')
start='(set-logic QF_LIA)\n'+''.join('(declare-const '+k+' Int)\n' for k in v)
check('mandatory_hole','(and (= J 1) (=> (= J 1) (= a 1)) (= f 0) (or (distinct f 0) (= a 0)))')
check('alternative_hole','(and (= J 1) (= f 0) (= a 0))','sat')
