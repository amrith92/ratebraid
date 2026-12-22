"""Symbolically execute javac's eight-way scans. Addresses relative to a single set.
All times, keys, hashes and array contents are symbolic. Check the bytecode for
the eligibility predicate before using it as a summary. Excludes exceptions."""
import sys,re,subprocess
from collections import defaultdict
from solver import solve
if not __debug__: raise SystemExit('assertions required')
dis=subprocess.check_output(['java','-XX:ActiveProcessorCount=1','-XX:TieredStopAtLevel=1',
 '-m','jdk.jdeps/com.sun.tools.javap.Main','-p','-c','-classpath',sys.argv[1],
 'io.ratebraid.core.CollisionReserve'],text=True)
def method(name):
    body=dis.split(' '+name+'(',1)[1].split('Code:',1)[1].split('\n\n',1)[0]
    ops={}
    for line in body.strip().splitlines():
        main,_,note=line.partition('//')
        pc,op,*args=main.split()
        ops[int(pc[:-1])]=(op,args,note.strip())
    return ops

# The lower three bits of the index are zero. The maximum start is length-8.
st=method('start')
assert [v[0] for v in st.values()]==('iload_1 aload_0 getfield iand istore_2 iload_2 iload_2 bipush iushr ixor ldc imul iconst_3 iushr aload_0 getfield arraylength bipush isub iand ireturn').split()
assert list(st.values())[-4][1]==['8'] and list(st.values())[-6][2]=='Field keys:[J'
for bits in range(3,21):
    size=1<<bits
    assert (size-8)&7==0
fields=['keys','due','residues','hints']
ints='protect k group next fraction now part idx'.split()
prefix='(set-logic QF_AUFLIA)\n'+''.join(f'(declare-const {i} Int)\n' for i in ints)+''.join(
    f'(declare-const {a} (Array Int Int))\n' for a in fields)+"""
(define-fun valid ((i Int)) Bool (and (<= 0 i) (< i 8)))
(define-fun expired ((i Int)) Bool (or (< (select due i) now)
  (and (= (select due i) now) (<= (select residues i) part))))
(define-fun mine ((i Int)) Bool (and (= (select keys i) k)
  (or (distinct (select due i) 0) (distinct (select residues i) 0))))
(assert (valid idx))
"""
def execute(name,frame):
    ops=method(name)
    after=dict(zip(ops,list(ops)[1:]))
    incoming=defaultdict(list)
    incoming[0,0].append(('true',{0:'self',**frame},[]))
    lines=[prefix]; checks=[]; ends=[]; stores=[]
    def sym(term,sort='Int'):
        id='s'+str(len(lines))
        lines.append(f'(declare-const {id} {sort})(assert (= {id} {term}))')
        return id
    for cycle in range(9):
        for pc,(op,args,note) in ops.items():
            states=incoming.pop((cycle,pc),[])
            if not states:continue
            # All jumps are forward except a counter loop with 8 iterations.
            guards=[s[0] for s in states]
            g=guards[0] if len(guards)==1 else sym('(or '+' '.join(guards)+')','Bool')
            def merge(vals):
                r=vals[-1]
                for cond,v in reversed(list(zip(guards[:-1],vals[:-1]))):
                    if v!=r:r=sym(f'(ite {cond} {v} {r})')
                return r
            frame={i:merge([f[i] for _,f,_ in states]) for i in set.intersection(*(set(f) for _,f,_ in states))}
            stack=[merge(list(v)) for v in zip(*(s[2] for s in states),strict=True)]
            def send(target,guard):
                it=cycle+int(target<=pc)
                if it>=9: checks.append(f'(not {guard})')
                else:incoming[it,target].append((guard,frame.copy(),stack.copy()))
            pop=stack.pop;push=stack.append
            if re.match('[ail](load|store)',op):
                i=int(args[0] if args else op[-1])
                if 'load' in op:push(frame[i])
                else:frame[i]=pop()
            elif op=='getfield':
                assert pop()=='self'
                push(note.split()[1].split(':')[0])
            elif op=='iand':
                assert pop()=='groupMask' and pop()=='code';push('group')
            elif op=='invokevirtual':
                if note=='Method start:(I)I':
                    assert pop()=='code' and pop()=='self';push('0')
                else:
                    assert note=='Method free:(IJJ)Z' and pop()=='part' and pop()=='now'
                    i=pop();assert pop()=='self'
                    checks.append(f'(=> {g} (valid {i}))')
                    push(f'(ite (expired {i}) 1 0)')
            elif op in ('laload','iaload'):
                i,a=pop(),pop()
                assert a in fields
                checks.append(f'(=> {g} (valid {i}))')
                push(f'(select {a} {i})')
            elif op in ('lastore','iastore'):
                v,i,a=pop(),pop(),pop()
                stores.append((g,a,i,v));checks.append(f'(=> {g} (valid {i}))')
            elif op=='iinc':
                i=int(args[0].strip(','));assert args[1]=='1'
                frame[i]=sym(f'(+ {frame[i]} 1)')
            elif op=='iadd':
                b,a=pop(),pop();push(f'(+ {a} {b})')
            elif op=='i2l':pass
            elif op=='lcmp':
                b,a=pop(),pop();push(f'(- {a} {b})')
            elif op=='bipush':push(args[0])
            elif op.startswith(('iconst_','lconst_')):push('(- 1)' if op.endswith('m1') else op[-1])
            elif op.startswith('if'):
                b,a=(pop(),pop()) if 'icmp' in op else ('0',pop())
                rel={'ge':'>=','lt':'<','ne':'distinct','eq':'=','gt':'>'}[op[-2:]]
                cond=f'({rel} {a} {b})'
                send(int(args[0]),sym(f'(and {g} {cond})','Bool'))
                g=sym(f'(and {g} (not {cond}))','Bool')
            elif op=='goto':
                send(int(args[0]),g);continue
            elif op in ('return','ireturn'):
                result=pop() if op=='ireturn' else '0'
                assert not stack
                ends.append((g,result));continue
            else:raise AssertionError(op)
            send(after[pc],g)
    assert not incoming
    checks.append('(or '+' '.join(a for a,_ in ends)+')')
    for g,r in ends:
        if name=='free':checks.append(f'(=> {g} (= {r} (ite (expired idx) 1 0)))')
        if name=='owner':checks.append(f'(=> {g} (and (=> (mine idx) (>= {r} 0)) (=> (>= {r} 0) (and (valid {r}) (mine {r})))))')
        if name=='commit':
            assert r in ['0','1']
            writes='(or '+' '.join(h for h,_,_,_ in stores)+')'
            checks.append(f'(=> {g} (= {writes} (= {r} 1)))')
            for h,a,j,v in stores:
                checks.append(f'(=> {h} (and (expired {j}) (=> (mine idx) (= {j} idx))))')
    if name=='commit':
        assert stores and len(stores)%3==0
        for begin in range(0,len(stores),3):
            group=stores[begin:begin+3]
            assert [(a,v) for g,a,i,v in group]==[('keys','k'),('due','next'),('residues','fraction')]
            assert len(set((g,i) for g,a,i,v in group))==1
        # Only a single group can publish in one invocation.
        checks.append('(<= (+ '+' '.join('(ite '+g+' 1 0)' for g,a,i,v in stores[::3])+') 1)')
    elif name=='markPending':
        assert stores and len(stores)%4==0
        checks.append('(<= (+ '+' '.join('(ite '+g+' 1 0)' for g,a,i,v in stores[::4])+') 1)')
        for begin in range(0,len(stores),4):
            bundle=stores[begin:begin+4]
            assert [(a,v) for g,a,i,v in bundle]==[('hints','group'),('keys','protect'),('due','0'),('residues','0')]
            assert len({(g,i) for g,a,i,v in bundle})==1
            g,_,i,_=bundle[0]
            checks.append(f'(=> {g} (expired {i}))')
            checks.append(f'(=> (and {g} (= (select due {i}) 0) (= (select residues {i}) 0) (distinct (select hints {i}) 0)) (< (select keys {i}) now))')
    elif name=='mark':assert set((a,v) for g,a,i,v in stores)=={('hints','group')}
    else:assert not stores
    # The analysed methods have no reads after writes (only final publications).
    if stores:
        seq=[v[0] for v in ops.values()]
        first=min(i for i,x in enumerate(seq) if x in ('lastore','iastore'))
        assert not set(seq[first:]) & {'iaload','laload','invokevirtual','goto','iinc'}
    query='\n'.join(lines)+'\n(assert (not (and '+' '.join(checks)+')))\n(check-sat)\n'
    if name=='commit':
        # Starting with two exact copies of k is invalid. A scan can only
        # refresh the first one. Keep this counterexample as a negative test.
        without=solve(query)
        print("duplicate_owner_input",without,flush=True)
        assert without=="sat"
        # Initially no owners. Only this commit can introduce k. For every
        # earlier occurrence, a successful write must be to that very slot.
        unique="(assert (<= (+ "+" ".join(f"(ite (mine {i}) 1 0)" for i in range(8))+") 1))"
        query=query.replace("(assert (valid idx))","(assert (valid idx))"+unique)
    got=solve(query)
    print(name,len(checks),got,flush=True)
    assert got=='unsat'
execute('free',{1:'idx',2:'now',4:'part'})
execute('owner',{1:'k',3:'code'})
execute('mark',{1:'code',2:'now',4:'part'})
execute('commit',{1:'k',3:'code',4:'next',6:'fraction',7:'now',9:'part'})

execute('markPending',{1:'code',2:'now',4:'part',6:'protect'})
