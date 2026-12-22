"""Symbolic counterexample search for the protocol's inductive steps.
All times are ordered logical ticks. One occurrence of a debit costs 100 units.
"""
from solver import solve
if not __debug__:raise SystemExit("assertions required")
def check(name,variables,body,bad=False):
    q='(set-logic QF_NIA)\n'+''.join('(declare-const '+v+' Int)\n' for v in variables.split())
    r=solve(q+'(assert (and '+body+'))\n(check-sat)')
    print(name,r)
    assert r==('sat' if bad else 'unsat')

# Treat one budget. The coordinator checks the aggregate after integer division.
check('weighted_floor','a b c d A B C D w R','''
(> a 0)(> b 0)(> c 0)(> d 0)(= w (+ a b c d))(> R 0)
(<= (* A w) (* a R))(<= (* B w) (* b R))(<= (* C w) (* c R))(<= (* D w) (* d R))
(> (+ A B C D) R)''')
# Per-owner lazy advance is a refinement of per-tick saturation while a grant is live.
check('lazy_settle','x a b c','''
(<= 0 x c)(>= a 0)(>= b 0)
(distinct (ite (> (+ x a b) c) c (+ x a b))
 (let ((y (ite (> (+ x a) c) c (+ x a)))) (ite (> (+ y b) c) c (+ y b))))''')
check('late_install_no_backfill','last end now next a b old new','''
(<= 0 last end now next)(>= a 0)(>= b 0)
(= old (* (- end last) a))(= new (* (- next now) b))
(> (+ old new) (+ (* (- end last) a) (* (- next end) b)))''')
check('half_open_nonoverlap','t e f','(<= 0 e)(< e f)(<= (* f 50) t)(< t (* (+ e 1) 50))')
check('replayed_install','e n t','(<= 0 e n)(= n (div t 50))(< e n)(<= n e)')
# Elementwise reduction per tick. Missing workers can discard any credit.
v='R X G '
conditions='(>= R 0)'
for i in range(4):
    v+=' '.join(c+str(i) for c in 'xrygb')+' '
    conditions+=f'''(<= 0 x{i} b{i})(>= r{i} 0)(>= g{i} 0)(<= 0 y{i} b{i})
    (<= (+ y{i} (* 100 g{i})) (+ x{i} r{i}))'''
conditions+='(<= (+ r0 r1 r2 r3) R)(= X (+ x0 x1 x2 x3))(= G (+ g0 g1 g2 g3))'
check('global_tick',v,conditions+'(> (+ y0 y1 y2 y3 (* 100 G)) (+ X R))')
check('interval_induction','X Y Z a b k B R','''
(<= 0 X B)(>= R 0)(>= k 0)(<= (+ Y (* 100 a)) (+ X (* k R)))
(<= (+ Z (* 100 b)) (+ Y R))(>= Z 0)
(> (* 100 (+ a b)) (+ B (* (+ k 1) R)))''')
check('worker_replacement','last stop resume now wait','''
(<= 0 last stop)(> wait 0)(>= resume (+ stop wait))(>= now resume)(< now (+ last wait))''')
check('tenant_recovery','old t','(<= 0 old 50000)(>= t 100)(< (+ old (* 10000 t)) 50000)')
# One serialized request. s,w,t are settled service, warehouse and tenant.
# A is eligibility of the envelope, P is placement success. D is the prior account deadline.
base='''(<= 0 s)(<= 0 w)(<= 0 t)(> p 0)(<= 0 A 1)(<= 0 P 1)
(= outer (ite (and (= A 1)(>= s 100)(>= w 100)) 1 0))
(= inner (ite (and (= P 1)(>= t 100)(>= now D)) 1 0))
(= j (ite (= outer 1) inner 0))
(= S (- s (* 100 j)))(= W (- w (* 100 j)))(= T (- t (* 100 j)))
(= E (ite (= j 1) (+ now p) D))'''
args='s w t p A P D outer inner j S W T E now'
bad='''(or (< S 0)(< W 0)(< T 0)
(and (= j 0) (or (distinct S s)(distinct W w)(distinct T t)(distinct E D)))
(and (= j 1) (or (< now D)(distinct E (+ now p))(distinct (- w W) 100)
(distinct (- t T) 100)(distinct (- s S) 100)(= A 0)(= P 0))))'''
check('four_way_commit',args,base+bad)
check('redis_refinement',args,base+'''(= P 1)
(distinct j (ite (and (= A 1)(>= now D)(>= s 100)(>= w 100)(>= t 100)) 1 0))''')
check('packed_redis','x t v','''(<= 0 x 60000)(<= 0 t 50000000)(= v (+ x (* t 1000000)))
(or (>= v 9007199254740992)(distinct x (mod v 1000000))(distinct t (div v 1000000)))''')
check('reject_partial_debit',args,base.replace('(- s (* 100 j))','(- s (* 100 outer))')+bad,True)
check('double_issue','R a b','(> R 0)(= a R)(= b R)(> (+ a b) R)',True)
check('crash_mints_burst','B spent after','(> B 0)(= spent B)(= after B)(> (+ spent after) B)',True)
check('forget_account','t a','(= t 3)(= a 2)(< t (+ a 100))',True)
check('old_grant_accepted_at_boundary','e t','(>= e 0)(= t (* (+ e 1) 50))(<= t (* (+ e 1) 50))',True)
