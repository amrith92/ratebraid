"""Rebuild all tables with Python 3 and standard library only."""
import csv, math, statistics, sys
from pathlib import Path
from collections import defaultdict

if not __debug__:
    raise RuntimeError("run with assertions enabled")
root = Path(sys.argv[1])
out = root/'results'
out.mkdir(exist_ok=True)


def rows(name):
    with (root/'raw'/(name+'.csv')).open() as f:
        yield from csv.DictReader(f)


def save(name, cols, data):
    with (out/(name+'.csv')).open('w') as f:
        w = csv.writer(f, lineterminator='\n')
        w.writerow(cols.split())
        w.writerows(data)


def counts(m, arm):
    # x and y are conditional on independent eligibility of every key.
    x = min(85+m, 90)
    if arm == 'endpoint' and m > 340:
        x = 100-min(40,415-m)
    return x, 100-x


def prediction(m, arm):
    if arm == 'blind':
        return 20.0
    x, y = counts(m, arm)
    v = max(0,x-m) if arm == 'current' else x*85/(85+m)
    return v+y*15/(415-m)


def variance(population, good, sample):
    q = good/population
    return sample*q*(1-q)*(population-sample)/(population-1)


def var(m, arm):
    if arm == 'blind':
        return variance(500,100,100)
    x, y = counts(m, arm)
    v = 0 if arm == 'current' else variance(85+m,85,x)
    return v + variance(415-m,15,y)


observed = defaultdict(list)
for r in rows('quality'):
    m, arm = int(r['m']), r['arm']
    v, o, vg, og = (int(r[k]) for k in ['v','o','vg','og'])
    assert 0 <= vg <= v and 0 <= og <= o and v+o == 100
    if arm != 'blind':
        assert (v,o) == counts(m,arm)
    if arm == 'current':
        assert vg == max(0,v-m)
    assert int(r['run']) == len(observed[m,arm])
    observed[m,arm].append(vg+og)
assert len(observed)==96 and all(len(group)==256 for group in observed.values())
table = []
for (m,arm),values in sorted(observed.items()):
    y = statistics.mean(values)
    mu = prediction(m,arm)
    se = math.sqrt(var(m,arm)/len(values))
    table.append([m,m/400,arm,round(mu,6),round(y,6),round(y-mu,6),round(se,6),
                  round((y-mu)/se,4) if se else 0])
save('quality','m fraction arm expected observed residual modelSE z',table)
# Use divisibility by 40 to split compromise levels for diagnostic comparisons.
fit = []
for arm in ['current','shuffle','endpoint','blind']:
    levels = sorted(m for m,a in observed if a==arm)
    train = [m for m in levels if m%40==0]
    test = [m for m in levels if m%40!=0]
    mean = lambda i: statistics.mean(observed[i,arm])
    mx = statistics.mean(train)
    my = statistics.mean(map(mean,train))
    slope = sum((m-mx)*(mean(m)-my) for m in train)/sum((m-mx)**2 for m in train)
    for label,model in [('constant',lambda m:my),('linear',lambda m:my+slope*(m-mx)),
                        ('order_aware',lambda m:prediction(m,arm))]:
        err = [mean(m)-model(m) for m in test]
        fit.append([arm,label,len(train),len(test),round(math.sqrt(statistics.mean(v*v for v in err)),5),
                    round(statistics.mean(map(abs,err)),5),round(max(map(abs,err)),5)])
save('fit','arm model trainLevels testLevels RMSE MAE maxError',fit)
# Check all integer splits by brute force, including the low-quality verified regime.
for m in range(401):
    best = max(x*85/(85+m)+(100-x)*15/(415-m) for x in range(60,91)
               if x<=85+m and 100-x<=415-m)
    assert math.isclose(best,prediction(m,'endpoint'))
# Largest initial interval of m meeting a target, including possible subsequent rebounds.
targets = []
for target in (85,80,70,60,50,40,30,20):
    for arm in ['current','shuffle']:
        bad = next(m for m in range(401) if prediction(m,arm)<target)
        targets.append([target,arm,bad-1,(bad-1)/400])
save('targets','minimumGood arm maxM maxFraction',targets)

D = 86400552963539
L, b = 2000000,40
d = 1+(D-1)//(L-b+1)
assert b+(D-1)//d <= L
pacing = []
for r in rows('pacing'):
    get = lambda key: int(r[key])
    assert get('grantedV') == get('offeredV')
    assert get('quantumNs') == d
    earned = get('sets')*1000000
    if r['phase']=='prefix':
        earned -= 1000000  # full bucket clips the first refill
    expected, left = divmod(get('initial')+earned,d)
    assert expected==get('grantedGood')+get('grantedBots') and left==get('remaining')
    assert get('maxEmptyMs') <= math.ceil(d/1e6)-1
    q=get('offeredGood')/(get('offeredGood')+get('offeredBots'))
    pacing.append([r['phase'],get('sets'),expected,get('grantedGood'),round(q*expected,4),
                   get('maxEmptyMs'),get('grantedV')])
assert len(pacing)==4
save('pacing','phase sets openGrants goodOpen expectedGoodOpen maxEmptyMs grantedV',pacing)

pairs = defaultdict(list)
for r in rows('queue'):
    group = (int(r['round']),int(r['stage']),r['mix'])
    pairs[group].append({k:int(v) for k,v in r.items() if k!='mix'})
assert len(pairs)==10
queue = []
for (trial,stage,mix),pair in sorted(pairs.items()):
    assert len(pair)==2 and {a['owner'] for a in pair}=={0,1}
    tot=lambda k:sum(a[k] for a in pair)
    high=lambda k:max(a[k] for a in pair)
    assert tot('offered')==high('count')==tot('accepted')+tot('drops')
    assert tot('offeredGood')==high('count')//5
    assert all(a['grants']<=a['accepted'] and a['peak']<=256 for a in pair)
    duration=high('drainedNs')/1e9
    rate=lambda k:round(tot(k)/duration,2)
    queue.append([trial,stage,mix,high('target'),round(duration,5),rate('offered'),rate('accepted'),
                  round(100*tot('drops')/tot('offered'),3),round(100*tot('dropGood')/tot('offeredGood'),3),
                  rate('grantedV'),rate('grantedOpen'),round((tot('grantedV')+tot('grantedOpen'))/duration,2),
                  round(high('offered')/tot('offered'),5),tot('keyRefused'),tot('samples'),
                  *[round(high(k)/1000,2) for k in ['queue99','elapsed99','scheduled99','late99']]])
save('queue','round stage mix target drainedSeconds offeredRate queuedRate dropPct goodDropPct '
     'verifiedRate openGoodRate goodRate maxOwnerShare keyRefused samples queue99us elapsed99us scheduled99us late99us',queue)
print('Validated 24,576 quality sets, 401 integer optima, 4 pacing phases and 10 queue stages.')

# Second independent JVM, stable storage and service state across seven stages.
for mode,period in [("soak",1000000),("horizon",1800000),("boundary",1400100)]:
    soak=defaultdict(list)
    for r in rows(mode):
        soak[int(r['stage'])].append({k:int(v) for k,v in r.items() if k!='mix'})
    assert sorted(soak)==list(range(7))
    data=[]
    cumulative=0
    elapsed=0
    for stage,pair in sorted(soak.items()):
        assert len(pair)==2
        total=lambda k:sum(r[k] for r in pair)
        worst=lambda k:max(r[k] for r in pair)
        assert total('offered')==total('accepted')+total('drops')==20000000
        duration=worst('drainedNs')/1e9
        elapsed+=duration
        cumulative+=total('grants')
        assert total("grants") <= 100 + math.ceil(100*worst("drainedNs")/period)
        if stage==0:
            initial_rate=cumulative/duration
            print('Projected nominal headroom depletion from first segment',round(5000000/initial_rate,2),'seconds')
        data.append([stage,round(elapsed,4),cumulative,round(total('offered')/duration),
                     round(total('grants')/duration),round((total('grantedV')+total('grantedOpen'))/duration),
                     round(total('grantedOpen')/duration),round(100*total('drops')/total('offered'),3),
                     total('keyRefused'),worst('queue99')/1000,worst('elapsed99')/1000,worst('scheduled99')/1000])
    save(mode,'stage activeSeconds cumulativeGrants offeredRate grantRate goodRate openGoodRate dropPct '
         'keyRefused queue99us elapsed99us scheduled99us',data)
    total_good = sum(r['grantedOpen']+r['grantedV'] for pr in soak.values() for r in pr)
    print(mode, 'seven 20M-offer stages verified, total good',total_good,'active rate',round(total_good/elapsed,2))
