"""Audit raw observations and emit matched block summaries without pooling calls."""
import csv
from collections import defaultdict
from pathlib import Path
from statistics import median
import sys
from matrix import cases


def audit(folder, local, blocks):
    rows = list(csv.DictReader((folder/'trials.csv').open()))
    arms = ('base','spin','combine')
    expected = {(n,pl,sh,o,b,a) for n,pl,sh,o in cases(local) for b in range(blocks) for a in arms}
    masks = {}
    topo = {}
    if not local:
        topo = {int(cpu):(int(core),int(sock)) for cpu,core,sock in
                csv.reader(x for x in (folder.parent/'topology.csv').read_text().splitlines() if not x.startswith('#'))}
    metrics = defaultdict(dict)
    calls = 0
    for row in rows:
        n,pl,sh,o,b,a = int(row['n']),row['place'],row['shape'],int(row['offer']),int(row['block']),row['arm']
        case = n,pl,sh,o
        expected.remove((*case,b,a))
        tag = f'{n}-{pl}-{sh}-{o}-{b}-{a}'
        original, = csv.DictReader((folder/(tag+'.csv')).open())
        assert all(row[k]==v for k,v in original.items())
        cpus = list(map(int,row['cpus'].split(',')))
        sockets = list(map(int,row['sockets'].split(',')))
        assert len(set(cpus))==n==len(sockets)
        if not local:
            assert len({topo[c] for c in cpus})==n and [topo[c][1] for c in cpus]==sockets
            assert len(set(sockets))==(1 if pl=='one' else 2)
            assert pl=='one' or sockets.count(0)==n//2
        assert masks.setdefault((case,b),cpus)==cpus
        worker = list(map(int,row['workers'].split('/')))
        r = {k:int(v) for k,v in original.items() if k!='workers'}
        count=r['calls']
        assert sum(worker)==count and min(worker)>0 and len(worker)==n-int('writer' in sh)
        assert 0<=r['useful']<=r['legit']<=count and r['useful']<=r['grants']<=count
        assert 0<=r['over500']<=r['over100']<=count
        assert (r['writerCalls']>0)==('writer' in sh)
        assert 0<r['p50']<=r['p99']<=r['p999']
        elapsed=r['elapsed']/1e9
        data={}
        if sh.startswith('diag'):
            assert r['assisted']+r['tenures']==count==r['grants']
            assert 0<=r['remote']<=r['changes']<r['tenures']
            assert 0<=r['assisted']+r['busy']<=2*r['tenures']
            assert pl=='split' or r['remote']==0
            assert a=='combine' or r['assisted']==r['busy']==0
            data.update({m+'_pct':r[m]*100/count for m in ('assisted','changes','remote','busy','tenures')})
        else:
            calls+=count
            assert not any(r[m] for m in ('assisted','changes','remote','busy','tenures'))
            if sh in ('funded','writer'):
                assert count==r['grants'] and r['cap']==-1
            else:
                assert r['grants']<=r['cap']==800+80000*r['elapsed']//10**9
                data['util_pct']=r['grants']*100/r['cap']
            if sh=='adversarial':
                assert r['grants']-r['useful']<=1000+1000*r['elapsed']//10**9
            if o:
                assert count==o*2 and r['scheduled999']>=r['p999']
            data.update({m+'_s':r[m]/elapsed for m in ('calls','grants','useful','writerCalls')})
            data.update({m+'_us':r[m]/1000 for m in ('p50','p99','p999','grant99','grant999','deny99',
                                                      'deny999','scheduled99','scheduled999') if r[m]>=0})
            data.update({m+'_pct':100*r[m]/count for m in ('over100','over500')})
            data['min_worker_pct']=100*min(worker)/count
            data['jain']=count**2/(len(worker)*sum(x*x for x in worker))
        for metric,value in data.items():
            metrics[case,metric][a,b]=value
    assert not expected
    with (folder.parent/'summary.csv').open('w') as output:
        writer=csv.writer(output)
        writer.writerow(['n','place','shape','offer','metric','reference','variant','pairs','median_ref',
                         'median_variant','median_ratio','min_ratio','max_ratio','higher','lower'])
        for (case,metric),d in sorted(metrics.items()):
            n,pl,sh,o=case
            comparisons=[(x,y,d,d) for x,y in [('base','spin'),('base','combine'),('spin','combine')]]
            if pl=='split' and ((n,'one',sh,o),metric) in metrics:
                other=metrics[(n,'one',sh,o),metric]
                comparisons.extend((x,x,other,d) for x in arms)
            for x,y,left,right in comparisons:
                pairs=[(left[x,i],right[y,i]) for i in range(blocks) if (x,i) in left and (y,i) in right]
                if not pairs:
                    continue
                vals=[v/u for u,v in pairs if u>0]
                summary=[median(vals),min(vals),max(vals)] if len(vals)==len(pairs) else ['']*3
                writer.writerow([*case,metric,('one-' if x==y else '')+x,y,len(pairs),
                                 *[median(z) for z in zip(*pairs)],*summary,
                                 sum(v>u for u,v in pairs),sum(v<u for u,v in pairs)])
    print(len(rows),'forks,',calls,'uninstrumented calls. All trial identities, masks and bounds checked.')


if __name__=='__main__':
    audit(Path(sys.argv[1]),sys.argv[2]=='guest',int(sys.argv[3]))
