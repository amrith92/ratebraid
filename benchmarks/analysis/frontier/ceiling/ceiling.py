"""Analytical ceilings for a fixed, distinct-key ready set and a no-expiry episode."""
from argparse import ArgumentParser
from fractions import Fraction
from math import comb, ceil
import json


def bound(v, a, c, r, p, s, floor):
    """v,a are good counts. c,r are attacker counts. All inputs nonnegative."""
    if min(v,a,c,r,p,s,floor) < 0:
        raise ValueError('negative counts')
    V, A = v+c, a+r
    qv, qa = Fraction(v,V or 1), Fraction(a,A or 1)
    total = min(p+s, V+min(s,A))
    low = max(0,total-min(s,A))
    high = min(V,total-min(A,s,floor))
    x = high if qv>=qa else low
    y = total-x
    result = dict(eligibleVerified=V,eligibleOpen=A,qualityVerified=float(qv),qualityOpen=float(qa),
                  sharedFirst=qv<qa,optimalVerified=x,optimalOpen=y,
                  optimalExpectedGood=float(x*qv+y*qa),
                  fixedPriorityRandom=float(high*qv+(total-high)*qa),
                  fixedPriorityHostile=float(max(0,high-c)+(total-high)*qa),
                  expectedOpenGood=float(y*qa),
                  guaranteedOpenGood=max(0,y-r))
    return result


def one_good(a,r,k):
    """Probability of at least one good open winner under uniform sampling."""
    if min(a,r,k)<0 or k>a+r:
        raise ValueError('invalid lottery')
    return 1-Fraction(comb(r,k),comb(a+r,k))


def design(headroom, guard, horizon_ns, burst, D, open_limit):
    if min(headroom,guard,horizon_ns,burst,D,open_limit)<0 or min(D,horizon_ns,burst)==0:
        raise ValueError('invalid sizing parameters')
    capacity=headroom-guard
    if capacity<=burst or open_limit>capacity:
        raise ValueError('insufficient headroom')
    return dict(usableHeadroom=capacity,episodeAverageUpper=capacity*1e9/horizon_ns,
                minimumServicePeriodNs=ceil(Fraction(burst*horizon_ns,capacity-burst)),
                persistentOpenRateUpper=open_limit*1e9/D,
                persistentTotalRateUpper=capacity*1e9/D)


if __name__=='__main__':
    p=ArgumentParser()
    for key,value in dict(v=85,a=15,c=0,r=400,p=60,s=40,floor=10,headroom=5000000,guard=1000000,
                          horizon_ns=70000000000,burst=100,D=86400552963539,open_limit=2000000).items():
        p.add_argument('--'+key,type=int,default=value)
    z=vars(p.parse_args())
    res=bound(*(z.pop(k) for k in ('v','a','c','r','p','s','floor')))
    print(json.dumps({**res,**design(**z)},indent=2))
