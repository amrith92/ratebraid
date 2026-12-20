"""Run with z3-solver 4.13.3.0. Symbolic bit vectors model Java's unsigned shifts."""
from z3 import BitVec, BitVecVal, Concat, Extract, LShR, Solver, ZeroExt, ULT, ULE, unsat, sat, get_version_string

print("Z3",get_version_string())
def v(name):
    return BitVec(name,64)
def check(message, condition, *assumptions):
    s=Solver()
    s.add(*assumptions)
    assert s.check()==sat, (message,"vacuous assumptions")
    s.add(~condition)
    r=s.check()
    if r!=unsat:
        raise AssertionError((message,r,s.model() if r==sat else "unknown"))
    print("proved",message)

tag,time=v('tag'),v('time')
w0,w1,w2=v('w0'),v('w1'),v('w2')
low=(LShR(tag,9) & ((1<<34)-1)) | (time<<34)
high=LShR(time,30)
before=Concat(w2,w1,w0)
payload=Concat(Extract(46,0,time),Extract(42,9,tag))
for offset in range(64):
    first=(w0 & ((1<<offset)-1)) | (low<<offset)
    middle=(high<<offset) | (0 if offset==0 else LShR(low,64-offset))
    if offset>47:
        last=(w2 & (-1<<(offset-47))) | LShR(high,64-offset)
    else:
        middle= (w1 & ~((1<<(17+offset))-1)) | middle
        last=w2
    field=((1<<81)-1)<<offset
    expected=(before & ~field) | (ZeroExt(111,payload)<<offset)
    check("fused-row-"+str(offset),Concat(last,middle,first)==expected,ULT(time,1<<47))
    # The low bits are the only data shared with the preceding slot.
    # A changed base or renewal always reloads from the current word.
    cached=v('cached')
    prefix=(1<<offset)-1
    saved=(cached & prefix) | (low<<offset)
    check("retained-prefix-"+str(offset),Concat(last,middle,saved)==expected,
          ULT(time,1<<47),(cached & prefix)==(w0 & prefix))
for i in range(32):
    j=4*(i%16)
    side=(LShR(tag,43)<<1) | (LShR(tag,8)&1)
    edited=(w0 & ~(15<<j)) | (side<<j)
    expected=(w0 & ~(15<<j)) | (ZeroExt(60,Concat(Extract(45,43,tag),Extract(8,8,tag)))<<j)
    check("side-"+str(i),edited==expected, ULT(tag,1<<46))
    for endian in ("little","big"):
        pos=i if endian=="little" else i^7
        lane=(pos%8) if endian=="little" else 7-pos%8
        assert lane==i%8 and pos//8==i//8
b,d=v("base"),v("deadline")
for bits in range(41,61):
    mask=(1<<bits)-1
    raw=d & mask
    check("lift-"+str(bits),b+((raw-b)&mask)==d, ULE(b,d),ULE(d-b,mask))
mark=1<<63
baseMask=((1<<63)-1) & ~((1<<40)-1)
check("mark-isolation",((w0 | mark)&baseMask)==(w0&baseMask))
check("advance-keeps-mark",(((w0 & ~baseMask)|(b&baseMask)) & mark)==(w0 & mark))
for c in range(2,8):
    bit=((c>>1)-1)*11
    unit=1 if c%2==0 else 33
    cur=LShR(w0,bit)&2047
    for change in (-1,1):
        nxt=w0+((change*unit)<<bit)
        check(f"route-{c}-{change}", LShR(nxt,33)==LShR(w0,33),
              ULE(cur,1088),ULE(cur+change*unit,1088))
print("All packed bit-vector checks passed.")
