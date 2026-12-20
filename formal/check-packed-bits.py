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
# WORDS. Independently assigned row fields and the one shared bit per lane.
mask47=(1<<47)-1
row=(LShR(tag,26)<<47) | time
fragment=Extract(25,10,tag)
cached=(w1<<17) & 0xffffffff00000000
for i in range(32):
    plane=((w0 & 0xffffffff) & ~(1<<i)) | ((LShR(tag,9)&1)<<i)
    header=plane | cached
    side=(LShR(tag,43)<<1) | (LShR(tag,8)&1)
    decoded=Concat(Extract(3,1,side),Extract(63,47,row),fragment,
                   Extract(i,i,header),Extract(0,0,side),Extract(7,0,tag))
    check("words-recover-"+str(i),Concat(decoded,Extract(46,0,row))==
          Concat(Extract(45,0,tag),Extract(46,0,time)),ULT(tag,1<<46),ULT(time,1<<47))
    check("words-independent-"+str(i),((header^w0) & (0xffffffff ^ (1<<i)))==0)
check("words-cache",LShR(header,32)==ZeroExt(32,Extract(46,15,w1)))
check("words-rebase",LShR((row & ~mask47) | w1,47)==LShR(row,47),ULT(w1,1<<47))
raw=LShR((d<<17) & 0xffffffff00000000,32)<<15
check("words-head-lift",b+((raw-b)&mask47)==(d & ~32767),
      ULE(b,d),ULE(d-b,mask47),(b & ((1<<40)-1))==0)
# Bind the payload proof to the literal Java tables. Check all 320 bytes
# for aliasing and padding, then prove addressing over every legal group.
from pathlib import Path
import re
java = (Path(__file__).resolve().parents[1] /
        'core/src/main/java/io/ratebraid/core/PackedLedger.java').read_text()
def offsets(name):
    body = re.search(name + r' = \{([\d,\s]+)\};', java).group(1)
    values = list(map(int, re.findall(r'\d+', body)))
    assert len(values) == 32
    return values
wide, narrow = offsets('LONG_AT'), offsets('SHORT_AT')
used = []
for positions, width in [(wide,8), (narrow,2)]:
    for pos in positions:
        assert pos % width == 0
        used.extend(range(pos,pos+width))
assert sorted(used) == list(range(320))
assert sum(x//64 == y//64 for x,y in zip(wide,narrow)) == 26
print("Checked exact aligned 320-byte partition of JAVA offsets")
# The 26-bit ROUTES limit gives at most 2^21 groups per stripe.
g = BitVec("payload_group",32)
for lane in range(32):
    slot = (g<<5)+lane
    start = (slot & ~31)*10
    check(f"line-bounds-{lane}",(start == g*320) &
          (ULT(start + wide[lane] + 7, (g+1)*320)) &
          (ULT(start + narrow[lane] + 1, (g+1)*320)) &
          (ULT((g+1)*320+63,1<<31)), ULT(g,1<<21))
    nxt = (slot & ~31) + ((slot+1)&31)
    check(f"line-successor-{lane}",(nxt != slot) & (LShR(nxt,5)==g) &
          (nxt == (g<<5) + (lane+1)%32),ULT(g,1<<21))
# Extract the same 32 bits even if the following row contains arbitrary key bits.
check("pipeline-header", LShR((row<<17) & 0xffffffff00000000,32)==LShR(time,15),
      ULT(time,1<<47))
# Reverse walk over ready positions and wraparound SPSC ring addressing.
ready = BitVec("ready",32)
later = BitVec("later",32)
one = BitVecVal(1,32)
for pos in range(32):
    bit = one << pos
    check(f"front-{pos}", ((ready | bit) & ((ready | bit)-1)) == (ready & ~bit),
          (ready & (bit-1)) == 0)
    if pos < 31:
        old = one << later
        updated = (ready & ~old) | bit
        check(f"link-{pos}", ((updated & bit) == bit) & ((updated & old) == 0) &
              (((updated ^ ready) & ~(bit | old)) == 0), ULT(pos,later), ULT(later,32))
seen = v("seen")
for stripe in range(64):
    mask = BitVecVal(1,64) << stripe
    check(f"stripe-{stripe}", ((seen | mask) & ((seen | mask)-1)) == (seen & ~mask),
          (seen & (mask-1)) == 0)
head,off = v("head"),v("offset")
for bits in range(31):
    mask = (1<<bits)-1
    index = (Extract(31,0,head)+Extract(31,0,off)) & mask
    check(f"ring-{bits}", ZeroExt(32,index) == ((head+off) & mask),
          ULT(off, min(32,1<<bits)))
from z3 import If
elapsed, cost = v('elapsed'), v('cost')
check("stage-clock", If(elapsed>0,If(elapsed<2*cost,elapsed,2*cost),0) ==
      If(elapsed<0,0,If(elapsed>2*cost,2*cost,elapsed)), cost>0, ULT(cost,1<<62))
# A saved header pair can be used only before an advance that cannot
# translate the stripe. The signed subtraction and sum cannot wrap.
now, span, projected = v("three_clock"), v("three_cost"), v("three_elapsed")
limit = 4 * 10**18
add = If(projected > 0, If(projected < 2*span, projected, 2*span), 0)
check("three-no-translation", (now+add >= now) & (now+add < limit),
      now >= 0, now < limit-2*span, span > 0, span <= 10**18)
saved, flag = v("three_saved"), v("three_live")
check("three-invalidation-sentinel",
      ((If(flag == 1, saved, -1) < 0) == ((flag != 1) | (LShR(saved,63) == 1))))
h0,h1,h2 = [v("three_hash"+str(i)) for i in range(3)]
for bits in range(7):
    mask = (1<<bits)-1
    owner = Extract(31,0,h0) & mask
    same = (((Extract(31,0,h1)^owner)&mask)==0) & (((Extract(31,0,h2)^owner)&mask)==0)
    check(f"three-owner-{bits}", same == (((h1&mask)==(h0&mask)) & ((h2&mask)==(h0&mask))))
    check(f"three-stripe-{bits}", ((h0&63)&mask)==ZeroExt(32,owner))
for bits in range(2,31):
    mask = (1<<bits)-1
    a,b,c = [(Extract(31,0,head)+i)&mask for i in range(3)]
    check(f"three-distinct-{bits}", (a!=b) & (b!=c) & (a!=c))
# BLOCKED rotates the split rows left by 17. Check both directions,
# including independent deadline rewrites used by clock translation.
from z3 import RotateLeft, RotateRight
bw = v("blocked_unrotated")
rw = RotateLeft(bw, 17)
hi = Extract(63, 32, rw)
lo = Extract(31, 0, rw)
undo = RotateRight(Concat(hi,lo), 17)
check("blocked-roundtrip", undo == bw)
check("blocked-successor", hi == Extract(46,15,bw))
check("blocked-cache-publish", (ZeroExt(32,hi)<<32) == ((bw<<17) & 0xffffffff00000000))
mask47 = (1<<47)-1
updated = (undo & ~mask47) | (time & mask47)
check("blocked-rebase", (Extract(63,47,updated) == Extract(63,47,bw)) &
      (Extract(46,0,updated) == Extract(46,0,time)))
check("blocked-rebase-floor", Extract(63,32,RotateLeft(updated,17)) == Extract(46,15,time))
# Check the actual 32-bit base and disjoint, naturally aligned subfields.
# Exhaustive Java byte-coverage and arbitrary-bit round trips run in WordPlacementTest.
stride = (g << 5)*10
occupied = set()
for lane in range(32):
    frag = 48+lane*2+(lane//6)*52 if lane<30 else 188+2*(lane-30)
    parts = [(frag,2)]
    if lane < 30:
        wide_at = lane*8+(lane//6)*16
        parts.append((wide_at,8))
        assert wide_at//64 == frag//64
    else:
        parts += [(316-64*(lane&1),4),(124-64*(lane&1),4)]
    for off,width in parts:
        assert off%width == 0
        assert occupied.isdisjoint(range(off,off+width))
        occupied.update(range(off,off+width))
        check(f"blocked-{lane}-{off}", ((stride+off)&(width-1)==0) &
              ULT(stride+off+width-1,(g+1)*320) & ULT((g+1)*320+63,1<<31), ULT(g,1<<21))
assert occupied == set(range(320))
# ROUTED presence mask, retirement scan and descriptor isolation.
rt = v("routed_tag")
rw = v("routed_word")
rlo = 0x7777777777777777
for c in range(1,8):
    diff = (rw ^ (2*c*0x1111111111111111)) & 0xeeeeeeeeeeeeeeee
    matches = ~(((diff & rlo) + rlo) | diff | rlo)
    for j in range(16):
        check(f"routed-sharer-{c}-{j}",
              (Extract(j*4+3,j*4+3,matches)==1) ==
              (Extract(j*4+3,j*4+1,rw)==c))
for x in range(8):
    indices = [x,8+x,16+(x&3),20+(x&3),24+(x&3),28+(x&1),30+(x&1)]
    chosen = (0x0101 << (rt&7)) | (0x01110000 << (rt&3)) | (0x50000000 << (rt&1))
    check(f"routed-mask-{x}", chosen == sum(1<<i for i in indices), rt&7==x)
    assert len(set(indices))==7
for i in range(32):
    mask = 1<<i
    check(f"routed-isolate-{i}",
          ((rw|mask)&~mask == (rw&~mask)) &
          ((rw&~mask)|mask == (rw|mask)) &
          (LShR(rw|mask,32)==LShR(rw,32)) &
          (LShR(rw&~mask,32)==LShR(rw,32)))
# Virgin reserve keys are zero. Marking a 58-bit payload must preserve
# both comparison and the primary address used to rebuild home marks.
p0, p1, salt = v("payload0"), v("payload1"), v("route_salt")
mark = (1<<63)
def reserve_address(x):
    z = ((x ^ salt)*0x9e3779b97f4a7c15) & ((1<<58)-1)
    return z ^ LShR(z,31)
check("virgin-nonzero", (p0|mark)!=0, ULT(p0,1<<58))
check("virgin-injective", ((p0|mark)==(p1|mark)) == (p0==p1), ULT(p0,1<<58), ULT(p1,1<<58))
check("virgin-home", reserve_address(p0|mark)==reserve_address(p0), ULT(p0,1<<58))
print("All packed bit-vector checks passed.")
