"""Finite occupancy distribution for PolicyReplay, with ideal independent slots."""
from functools import lru_cache


@lru_cache(None)
def distribution(compromised, bot_pct):
    # Attackers arrive before the 15 honest open principals. Verified
    # principals do not draw tickets. No slot expires inside this set.
    prob={(0,0):1.0}
    for honest,count,eligible in [(0,400-compromised,bot_pct/100),(1,15,.8)]:
        for _ in range(count):
            nxt={}
            for (bad,good),mass in prob.items():
                success=eligible*(128-bad-good)/128
                nxt[bad,good]=nxt.get((bad,good),0)+mass*(1-success)
                if success:
                    pair=(bad+1-honest,good+honest)
                    nxt[pair]=nxt.get(pair,0)+mass*success
            prob=nxt
    assert abs(sum(prob.values())-1)<1e-10
    return prob


def predict(m,bot_pct,priority):
    mean=optimum=tickets=0.0
    for (bad,good),mass in distribution(m,bot_pct).items():
        issued=bad+good
        paid=min(issued,10)*good/max(1,issued)
        verified=85+m
        ordinary=415-m-issued
        vq=85/verified
        oq=(15-good)/max(1,ordinary)
        # All 90 ordinary grants fit. The open share cap is slack for
        # verified-first because at least 85 verified candidates compete.
        def reward(x):
            return paid+x*vq+(90-x)*oq
        high=min(90,verified)
        low=max(0,90-ordinary)
        if priority:
            mean+=mass*reward(high)
        else:
            mean+=mass*(paid+90*(100-good)/(500-issued))
        optimum+=mass*max(reward(low),reward(high))
        tickets+=mass*paid
    assert 0<=mean<=optimum+1e-8 and optimum<=100+1e-8
    return mean,tickets,optimum


if __name__=='__main__':
    # Coupling with the same hash slots gives a monotone newcomer reward
    # as the attacking eligibility threshold increases.
    lo,hi=0.,100.
    for _ in range(15):
        middle=(lo+hi)/2
        if predict(0,middle,True)[1]>=5:
            lo=middle
        else:
            hi=middle
    print('Percent attacker eligibility at five good tickets',lo,hi)
    for m in (20,21):
        print('Compromised',m,'class oracle',predict(m,1,True)[2])
