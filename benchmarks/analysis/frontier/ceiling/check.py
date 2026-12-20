"""Independent enumeration of feasible pairs for small demand, including empty classes."""
import itertools
from fractions import Fraction
from ceiling import bound, one_good, design

if not __debug__:
    raise RuntimeError("assertions required")
count=0
for v,a,c,r,p,s,f in itertools.product(range(4),repeat=7):
    b=bound(v,a,c,r,p,s,f)
    V,A=v+c,a+r
    qv,qa=Fraction(v,V or 1),Fraction(a,A or 1)
    feasible=[(x,y) for x in range(V+1) for y in range(A+1)
              if y<=s and x+y<=p+s and y>=min(f,A,s)]
    assert (b['optimalVerified'],b['optimalOpen']) in feasible
    assert float(max(x*qv+y*qa for x,y in feasible))==b['optimalExpectedGood']
    count+=1
assert one_good(15,400,73)<Fraction(95,100)<=one_good(15,400,74)
assert design(5000000,1000000,70000000000,100,86400552963539,2000000)['minimumServicePeriodNs']==1750044
print(count,'distinct input tuples checked with rational objective and integer allocation.')
