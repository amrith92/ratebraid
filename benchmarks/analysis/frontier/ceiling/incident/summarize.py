"""Verify offer, class, lane and incumbent accounts before reporting summaries."""
import csv
import statistics
import sys
from pathlib import Path

if not __debug__:
    raise RuntimeError('assertions required')
root=Path(sys.argv[1])
dest=root/'results'
dest.mkdir(exist_ok=True)


def read(name):
    with (root/'raw'/(name+'.csv')).open() as f:
        return [{k:int(v) if v.lstrip('-').isdigit() else v for k,v in row.items()} for row in csv.DictReader(f)]


def save(name,columns,rows):
    with (dest/(name+'.csv')).open('w') as f:
        out=csv.writer(f,lineterminator='\n')
        out.writerow(columns.split())
        out.writerows(rows)


def total(rows,key):
    return sum(r[key] for r in rows)


quality=[]
data=read('audit')
assert len(data)==80
for leak in (1,10):
    for kind,floor,censor in [('raw',0,0),('sampled',0,0),('sampled',10,0),('sampled',10,50)]:
        series=[r for r in data if (r['leak'],r['audit'],r['floor'],r['censor'])==(leak,kind,floor,censor)]
        assert [r['window'] for r in series]==list(range(10))
        assert [r['compromised'] for r in series]==[0,0,40,200,340,360,400,400,0,0]
        for r in series:
            assert r['samples']==r['vSamples']+r['oSamples']+r['tSamples']
            assert r['og']==r['unaided']+r['goodTickets'] and r['goodTickets']+r['badTickets']<=128*10
            assert r['vg']+r['og']<=r['grants']<=12800
            assert 0<=r['missing']<=r['samples'] and (censor>0 or r['missing']==0)
            if kind=='sampled':
                assert r['samples']>r['denialSamples']>0
            quality.append([kind,floor,censor,leak,r['window'],r['compromised'],r['priority'],
                            round((r['vg']+r['og'])/128,4),
                            *[round(r[k]/128,4) for k in ['vg','og','unaided','goodTickets','badTickets']],
                            r['samples'],r['missing'],r['denialSamples']])
save('quality','audit floor censor leakage window compromised priority good verified open unaided '
     'goodTickets badTickets sampled missing denialSamples',quality)

longrun=[]
for mode in ['true','false']:
    data=read('renew-'+mode)
    assert len(data)==12
    for day in [1,2,3]:
        rows=[r for r in data if r['day']==day]
        assert sorted(r['owner'] for r in rows)==list(range(4))
        assert total(rows,'incumbents')==100000000 and total(rows,'spare')==5000000
        assert total(rows,'offered')==10000000
        for r in rows:
            assert r['steady']==mode and r['incumbents']+r['spare']==26250000
            assert r['renewed']<=r['incumbents'] and r['added']+r['placementDenied']<=r['offered']
            assert max(r['live'],r['added'])<=r['spare']
            assert r['minHour']*24<=r['added']<=r['maxHour']*24
            if mode=='true':
                D=86400552963539
                span=65*((D+63)//64)
                spacing=1+(span-1)//(r['spare']-32+1)
                assert r['added']<=32+(D-1)//spacing
        added=total(rows,'added')
        longrun.append([mode,day,added,round(added/86400.552963539,3),100000000-total(rows,'renewed'),
                        total(rows,'placementDenied'),total(rows,'live'),min(r['minHour'] for r in rows),
                        max(r['maxHour'] for r in rows),total(rows,'retryChecks')])
save('renewal','steady day fresh freshPerSecond renewalMisses placementDenied endLive '
     'minOwnerHour maxOwnerHour retryChecks',longrun)

stages=[]
arms=[]
metrics=['queue99','local99','scheduled99','grant99','good99','goodScheduled99']
for name in ['control','bounded','wide','short','repeat','middle']:
    data=read(name)
    assert len(data)==14
    perstage=[]
    for owner in (0,1):
        rows=[r for r in data if r['owner']==owner]
        assert [r['stage'] for r in rows]==list(range(7))
        tk=total(rows,'ticketGood')+total(rows,'ticketBad')
        assert tk<=350000 and total(rows,'grants')-tk<=52150000-[49999813,50000187][owner]
        for r in rows:
            assert r['mode']==('control' if name=='repeat' else name)
            assert r['offers']==r['processed']+r['expired']+r['drops']
            assert r['good']>=r['dropGood']+r['expiredGood']+r['verified']+r['open']
            assert r['grants']<=r['processed'] and r['grants']>=r['verified']+r['open']
            assert 0<r['honest']<=r['retries']<=r['samples']<=r['offers']-r['drops']
            assert r['ticketGood']<=r['open'] and r['priority']<=r['reports']
            assert r['floor']==(0 if name in ('control','repeat') else 10)
            assert r['cap']==(32 if name in ('bounded','short') else 128 if name=='middle' else 256)
            assert r['expired']==0 or name in ('bounded','middle')
            assert min(r[k] for k in metrics)>0
    for stage in range(7):
        rows=[r for r in data if r['stage']==stage]
        assert total(rows,'offers')==20000000 and total(rows,'good')==4000000
        assert rows[0]['ns']==rows[1]['ns']
        tails=[max(r[k] for r in rows) for k in metrics]
        perstage.append(tails)
        stages.append([name,stage,rows[0]['ns'],total(rows,'verified')+total(rows,'open'),
                       total(rows,'open')-total(rows,'ticketGood'),total(rows,'dropGood'),total(rows,'expiredGood'),*tails])
    good=total(data,'verified')+total(data,'open')
    lost=total(data,'expiredGood')+total(data,'dropGood')
    duration=total(data,'ns')/2e9
    arms.append([name,good,round(good/duration),total(data,'open'),total(data,'open')-total(data,'ticketGood'),
                 total(data,'drops'),total(data,'expired'),lost,round(100*lost/28000000,3),total(data,'keyDenied'),
                 *[statistics.median(col) for col in zip(*perstage)],max(r['good99'] for r in data)])
save('stages','arm stage ns good unaided dropGood expiredGood '+' '.join(metrics),stages)
save('queue','arm good goodPerSecond open unaided drops expired lostGood lostGoodPct keyDenied '
     +' '.join(metrics)+' worstGood99',arms)
print('Checked 840M scheduled offers, 5.12M identity offers and 600M renewals plus 60M fresh offers.')
