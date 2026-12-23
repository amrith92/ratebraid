"""Tag-index obligations and negative controls."""
from solver import solve
if not __debug__:
    raise SystemExit("assertions required")
v="O H R L J D S B U V n p t a b f g m w x y".split()
start='(set-logic QF_LIA)\n'+''.join('(declare-const '+k+' Int)\n' for k in v)
def check(label,statement,want='unsat'):
 script=start+'(assert '+statement+')\n(check-sat)\n'
 result=solve(script);print(label,result)
 assert result==want
# Search for counterexamples. B buckets, a,b bucket ids, x,y logical blocks,
# H head. Every reachable directory uses one power of two in [1,65536].
check('directory_range','(and (<= 1 B 65536) (<= 0 a) (< a B) (= p (+ B (* 8 a) (mod x 8))) (or (< p B) (>= p (* 9 B)) (> p 2147483647)))')
check('directory_injective','(and (<= 0 x 7) (<= 0 y 7) (or (distinct x y) (distinct a b)) (= (+ (* 8 a) (mod (+ H x) 8)) (+ (* 8 b) (mod (+ H y) 8))))')
check('physical','(and (<= 1 a b 33554432) (<= 0 x 15) (= p (+ (* 16 (- a 1)) x)) (or (< p 0) (>= p (* 16 b)) (> (+ p 1) 2147483647) (>= (div p 4) (* 4 b))))')
check('distinct_blocks','(and (distinct a b) (<= 0 x 15) (<= 0 y 15) (= (+ (* 16 a) x) (+ (* 16 b) y)))')
check('narrow','(and (<= 1 a 65535) (distinct (mod a 65536) a))')
check('header','(and (<= 0 H 7) (<= 0 n 128) (= p (+ (* H 256) n)) (or (> p 65535) (distinct H (div p 256)) (distinct n (mod p 256))))')
# After count a whole leading blocks are returned, an untouched block x
# is still reachable at x-a under the new head.
check('retain','(and (<= 0 a x 7) (distinct (mod (+ H x) 8) (mod (+ (mod (+ H a) 8) (- x a)) 8)))')
# unit grants in a monotonic virtual clock, in billionths of a nano-permit
check('ceiling','(and (<= 0 a 999999999) (= f (* (div (+ a 3906249) 3906250) 3906250)) (or (< f a) (>= (- f a) 3906250) (> f 1000000000)))')
check('fifo_retire','(and (<= a b) (= f (div (+ a 3906249) 3906250)) (= g (div (+ b 3906249) 3906250)) (<= g t) (> f t))')
check('translate','(and (<= 0 x 281474976710655) (<= 0 y) (= a (ite (> y 281474976710656) 281474976710656 y)) (= b (ite (> x a) (- x a) 0)) (or (and (> x y) (distinct (+ b y) x)) (and (<= x y) (distinct b 0))))')
# For every retained grant the tag probe returns an equal/later deadline.
# Conservative fallback is a precondition. Alias updates take the latest.
check('alias','(and (<= a f) (<= b g) (= D (ite (> f g) f g)) (<= D t) (or (> a t) (> b t)))')
# Root available O after elapsed refill R clipped to B. D current key
# due, f conservative representation. J=1 for grant, else zero.
policy='''(and (<= 0 O B) (>= R 0) (= U (ite (> (+ O R) B) B (+ O R)))
 (>= f D) (> p 0) (= J (ite (and (>= U 1) (>= t f)) 1 0))
 (= V (- U J)) (= L (ite (= J 1) (+ t p) D)))'''
check('conservation',f'(and {policy} (or (< V 0) (> (+ V J) (+ O R)) (> V B) (and (= J 1) (or (< t D) (< L (+ t p))))))')
check('atomic',f'(and {policy} (or (and (= J 0) (or (distinct V U) (distinct L D))) (and (= J 1) (or (distinct V (- U 1)) (distinct L (+ t p))))))')
check('broken_truncation','(and (= a 65536) (= (mod a 65536) 0))','sat')
check('broken_round_down','(and (<= 0 a 999999999) (< (* (div a 3906250) 3906250) a))','sat')
# Wide layout requires ALL valid lanes expired. Quantify arbitrary lane x
# (zero-based physical slot) and show its 1-based deadline is tested.
check('wide_retire','(and (<= 0 a) (<= 1 n 16) (<= a x) (< x (+ a n)) (not (or (and (<= (+ a 1) (+ x 1)) (< (+ x 1) (+ a n))) (= (+ x 1) (+ a n)))))')
check('wide_renew','(and (<= 0 a f 281474976710655) (<= 0 b g 281474976710655) (= D (ite (> f g) f g)) (or (< D a) (< D b) (> D 281474976710655)))')
check('broken_tail_only','(and (> a t) (<= b t) (>= a b))','sat')
# Bit-accurate tag scan. LOW has 15 set low bits in each 16-bit field.
start='''(set-logic QF_BV)
(declare-const w (_ BitVec 64))
(define-fun lo () (_ BitVec 64) #x7fff7fff7fff7fff)
(define-fun hit () (_ BitVec 64)
 (bvnot (bvor (bvadd (bvand w lo) lo) (bvor w lo))))
'''
for j in range(4):
 end=j*16+15
 check('matches'+str(j),f'(distinct (= ((_ extract {end} {end}) hit) #b1) (= ((_ extract {end} {j*16}) w) #x0000))')
check('pack48','(distinct ((_ extract 47 0) w) (concat ((_ extract 47 16) w) ((_ extract 15 0) w)))')
start="(set-logic QF_LIA)\n"+"".join("(declare-const "+k+" Int)\n" for k in v)
# One block owner or free. Borrow and release are serialized transitions.
check('ownership','(and (<= 0 a 1) (<= 0 b 1) (<= 0 f 1) (= (+ a b f) 1) (or (and (= f 1) (= x (+ a 1)) (= y b) (= g 0)) (and (= a 1) (= x 0) (= y b) (= g 1))) (or (distinct (+ x y g) 1) (and (> x 0) (> y 0))))')
# In-place filter induction. At processed prefix x, y kept lanes are
# packed in input order; current lane survival bit is a. A surviving
# lane is copied before any later unread input, and below returned blocks.
check('filter_step','(and (<= 0 y x) (< x n) (<= n 128) (<= 0 a 1) (= g (+ y a)) (or (> g (+ x 1)) (and (= a 1) (or (> y x) (>= y g))) (< g y)))')
check('filter_release','(and (<= 0 x) (< x y) (<= y n 128) (>= (div x 16) (div (+ y 15) 16)))')
check('filter_zero','(and (<= 0 y n 128) (= a (* 16 (div (+ y 15) 16))) (or (< a y) (>= a (+ y 16)) (> a 128)))')
check('filter_live','(and (<= D f) (> D t) (not (> f t)))')
start='''(set-logic QF_BV)
(declare-const w (_ BitVec 64))
(declare-const v (_ BitVec 64))
(declare-const s (_ BitVec 64))
(define-fun m () (_ BitVec 64) (bvshl #x000000000000ffff s))
(define-fun u () (_ BitVec 64) (bvor (bvand w (bvnot m)) (bvand (bvshl v s) m)))
'''
check('lane_copy','(and (bvule s #x0000000000000030) (or (distinct (bvand (bvlshr u s) #x000000000000ffff) (bvand v #x000000000000ffff)) (distinct (bvand u (bvnot m)) (bvand w (bvnot m)))))')

# Inductive refinement for a live witness. T stores its routing tag, W its ticks.
# Prefix [0,y) already filtered, input [x,n) untouched. Logical addresses
# are distinct by ownership and directory_injective above. Choose any witness i.
start = """(set-logic QF_ALIA)
(declare-const T (Array Int Int))
(declare-const W (Array Int Int))
""" + ''.join('(declare-const '+k+' Int)\n' for k in ['i','x','y','n','d','t','tag'])
prefix = """(and (<= 0 y x) (< x n) (<= n 128) (> d t)
    (or (and (<= 0 i) (< i y)) (and (<= x i) (< i n)))
    (= (select T i) tag) (>= (select W i) d))"""
def step(destination):
    return f"""(and {prefix}
    (let ((move (> (select W x) t)))
    (let ((N (ite move (+ y 1) y))
          (j (ite (= i x) y i))
          (A (ite move (store T {destination} (select T x)) T))
          (B (ite move (store W {destination} (select W x)) W)))
    (or (> N (+ x 1)) (distinct (select A j) tag) (< (select B j) d)
        (not (or (< j N) (and (> j x) (< j n))))))))"""
check('prefix_witness',step('y'))
check('broken_destination',step('(+ y 1)'),'sat')
check('clear_tail','(and (<= 0 i) (< i y) (<= y x) (< x 128) (distinct (select (store T x 0) i) (select T i)))')
# Arbitrary alias or fallback state. Replacing a bank is allowed only
# after expiry. A subsequent spill at b >= a cannot shorten its coverage.
start='(set-logic QF_LIA)\n'+''.join('(declare-const '+k+' Int)\n' for k in v)
check('fallback','(and (> p 0) (<= a b) (<= D (+ a p)) (> D t) (or (< (+ b p) D) (<= (+ a p) t)))')
check('lookup_max','(and (> D t) (or (<= D a) (<= D b)) (<= (ite (> a b) a b) t))')
# Two keyed permits + pinned root at the joined effective time. An accepted
# key is represented either by the inserted witness or by a fallback bank.
# Unselected alternatives and duplicates are outside this obligation.
pre="""(and (<= 0 O B) (>= R 0) (= U (ite (> (+ O R) B) B (+ O R)))
   (>= f D) (>= g H) (> p 0) (> m 0)
   (= J (ite (and (>= U 1) (>= t f) (>= t g)) 1 0))
   (= V (- U J)) (= a (ite (= J 1) (+ t p) D)) (= b (ite (= J 1) (+ t m) H)))"""
check('joined_conservation',f'(and {pre} (or (< V 0) (> (+ V J) (+ O R)) (> V B) (and (= J 1) (or (> D t) (> H t) (< (- a D) p) (< (- b H) m)))))')
check('joined_atomic',f'(and {pre} (not (or (and (= J 0) (= V U) (= a D) (= b H)) (and (= J 1) (= V (- U 1)) (= a (+ t p)) (= b (+ t m))))))')
check('broken_debit',f'(and {pre} (= J 0) (> U 0) (distinct (- U 1) V))','sat')
# For every lane with integer deadline a and fractional residue f, L is a
# lower bound on its whole deadline (in the current origin). A newly stored
# deadline b can be earlier. Renewing a tag takes max, deleting a subset
# preserves the bound, and changing origin resets the bound to zero.
check('floor_insert', '''(and (<= 0 L a) (<= 0 b)
 (= x (* 524288 (div (ite (< L b) L b) 524288))) (or (> x a) (> x b)))''')
check('floor_first_or_rescan', '(and (<= 0 b a) (> (* 524288 (div b 524288)) a))')
check('floor_renew', '(and (<= 0 L a) (> L (ite (> a b) a b)))')
check('floor_reset', '(and (<= 0 a) (> 0 (ite (< a x) 0 (- a x))))')
live_floor = '(and (<= 0 L a) (<= 0 f 999999999) (<= 0 g 999999999) (<= 0 t))'
expired_lane = '(<= (+ (* a 1000000000) f) (+ (* t 1000000000) g))'
check('floor_skip', f'(and {live_floor} (< t L) {expired_lane})')
check('broken_skip_equality', f'(and {live_floor} (<= t L) {expired_lane})', 'sat')
check('broken_retain_on_insert', '(and (<= 0 b t) (< t L) (<= L a))', 'sat')
