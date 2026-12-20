"""Validate a complete opt-in comparison and summarize goodput by lane."""
import csv
import sys
from pathlib import Path
from credential_model import predict

if not __debug__:
    raise ValueError('assertions must be enabled')
root=Path(sys.argv[1])
dest=root/'results'
dest.mkdir(exist_ok=True)


def save(name,columns,data):
    with (dest/name).open('w') as f:
        w=csv.writer(f,lineterminator='\n')
        w.writerow(columns.split())
        w.writerows(data)


def read(name):
    with (root/'raw'/name).open() as f:
        return list(csv.DictReader(f))


stages=[]
arms=[]
names=['fixed','unreserved','protected','repeat']
for name in names:
    data=read(name+'.csv')
    assert len(data)==14
    totals=[0,0]
    duration=0
    for i in range(7):
        group=data[2*i:2*i+2]
        assert {int(r['owner']) for r in group}=={0,1}
        for r in group:
            assert int(r['stage'])==i and int(r['target'])==2000000 and r['mix']=='skew'
            assert int(r['offered'])==int(r['accepted'])+int(r['drops'])
            assert int(r['grants'])>=int(r['grantedV'])+int(r['grantedOpen'])
            assert int(r['goodTickets'])+int(r['badTickets'])<=int(r['issued'])
            assert int(r['goodTickets'])<=int(r['grantedOpen'])
            assert int(r['grants'])<=int(r['accepted'])
            totals[int(r['owner'])]+=int(r['grants'])
        s=lambda key:sum(int(r[key]) for r in group)
        maximum=lambda key:max(int(r[key]) for r in group)
        assert s('offered')==20000000
        assert s('offeredGood')==4000000 and s('offeredV')==3400000
        assert s('grantedOpen')<=600000 and s('grantedV')<=3400000
        assert s('samples')>0
        t=maximum('drainedNs')/1e9
        duration+=t
        good=s('grantedV')+s('grantedOpen')
        stages.append([name,i,round(t,4),s('grants'),good,round(good/t),s('grantedV'),s('grantedOpen'),
                       s('goodTickets'),s('badTickets'),s('keyRefused'),s('debtDenied'),
                       round(100*s('drops')/20000000,3),maximum('elapsed99'),maximum('scheduled99')])
    s=lambda key:sum(int(r[key]) for r in data)
    if name!='fixed':
        # Opening counts are deterministic for the canonical stream and owner routing.
        assert totals[0]<=52500000-49999813 and totals[1]<=52500000-50000187
        for owner in (0,1):
            passes=sum(int(r['goodTickets'])+int(r['badTickets'])
                       for r in data if int(r['owner'])==owner)
            assert totals[owner]-passes<=52150000-[49999813,50000187][owner]
            assert sum(int(r['goodTickets'])+int(r['badTickets'])
                       for r in data if int(r['owner'])==owner)<=350000
    good=s('grantedV')+s('grantedOpen')
    arms.append([name,s('grants'),good,round(good/duration),stages[-1][5],s('grantedV'),s('grantedOpen'),
                 s('issued'),s('goodTickets'),s('badTickets'),s('keyRefused'),s('drops')])
save('survival-stages.csv','arm stage seconds grants good goodPerSecond verifiedGood openGood passGood passBad '
     'keyDenied debtDenied dropPct local99Ns scheduled99Ns',stages)
save('survival.csv','arm grants good meanGoodPerSecond finalGoodPerSecond verifiedGood openGood issued passGood '
     'passBad keyDenied drops',arms)

curves=[]
seen=set()
for r in read('policy.csv'):
    v=lambda key:int(r[key])
    n=v('sets')
    assert n==128
    key=(v('compromised'),r['audit'],v('botEligibilityPct'))
    assert key not in seen
    seen.add(key)
    assert 0<=v('verifiedGood')<=85*n and 0<=v('openGood')<=15*n
    if v('compromised')==0 and r['audit']=='current':
        assert v('verifiedGood')==85*n
    assert v('grants')==v('verifiedGood')+v('openGood')+v('verifiedBad')+v('openBad')<=n*100
    assert v('goodTickets')+v('badTickets')<=min(n*10,v('issued'))
    if r['audit']=='absent':
        assert r['priority']=='false'
    if r['audit']=='lagged':
        assert r['priority']=='true'
    curves.append([*key,r['priority'],round((v('verifiedGood')+v('openGood'))/n,4),
                   *[round(v(k)/n,4) for k in ['verifiedGood','openGood','goodTickets','badTickets','grants']]])
expected={(m,mode,bot) for m in [0,10,40,71,90,200,320,340,360,400]
          for mode in ['current','lagged','absent']
          for bot in ([0,1,10,50,100] if mode=='current' else [1])}
assert seen==expected
save('survival-quality.csv','compromised audit botEligibilityPct priority good verifiedGood openGood passGood '
     'passBad grants',curves)
print('Validated 560 million queue offers and',len(curves)*128,'policy sets.')

model=[]
for m,audit,bot,priority,good,vg,og,pg,pb,grants in curves:
    predicted,passes,ceiling=predict(m,bot,priority=='true')
    model.append([m,audit,bot,good,round(predicted,4),round(passes,4),round(ceiling,4),
                  round(abs(good-predicted),4)])
save('survival-model.csv','compromised audit botEligibilityPct observed predicted predictedPassGood '
     'classOracle absoluteError',model)
print('Mean absolute error per set',round(sum(r[-1] for r in model)/len(model),4))
