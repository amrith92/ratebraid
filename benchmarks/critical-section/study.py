"""Four callers, balanced JVM order, independent forks and diagnostic builds."""
import csv, pathlib, statistics, subprocess, sys

arms=['base-fixed','split-fixed','base-adaptive','split-adaptive']
cases=[('shared','resident',400000),('shared','skew',600000),('escrow','skew',600000),
       ('escrow2','skew',600000),('shared','burst',600000),('escrow','burst',600000)]
fields='arm mode shape rate seed n grants denies retryGranted grant100 elapsed'.split()
fields += [metric+q for metric in ('queue','service','total','granted','denied','wait','hold')
           for q in ('50','99','999')]+['cpu','runqueue','slices']
def launch(output,cpus,small=False):
    output.mkdir(exist_ok=True,parents=True)
    for arm in ('base','split','diag-base','diag-split'):
        subprocess.run(['java','-Djava.library.path=.','-cp',arm+':classes:base.jar',
                        'io.ratebraid.core.SplitCheck'],check=True)
    for diag in (False,True):
        count=1 if small else (2 if diag else 8)
        n=16000 if small else 256000
        name='guards' if diag else 'timed'
        with (output/(name+'.csv')).open('w') as f:
            writer=csv.writer(f,lineterminator='\n')
            writer.writerow(fields)
            for block in range(count):
                for t in range(2 if small else len(cases)):
                    mode,shape,rate=cases[(0,3)[t] if small else (t+block)%len(cases)]
                    for j in ((0,1) if small else (0,1,3,2)):
                        arm=arms[(j+block+(2*t if small else 0))%4]
                        ver=('diag-' if diag else '')+arm.split('-')[0]
                        seed=1800+block
                        log=output/f'{name}-{arm}-{mode}-{shape}-{seed}.gc'
                        cmd=['java','-Xms512m','-Xmx512m','-Xbatch','-XX:+UseSerialGC',
                             '-XX:-UsePerfData','-Djava.library.path=.','-Dwarm='+('1' if small else '6'),
                             '-Xlog:gc,safepoint:file='+str(log),'-cp',ver+':classes:base.jar',
                             'io.ratebraid.core.OpenPairs',arm,mode,shape,str(rate),str(seed),cpus,str(n)]
                        raw=subprocess.check_output(cmd,text=True,timeout=100).strip().splitlines()
                        assert len(raw)==1,raw
                        row=raw[0].split(',')
                        assert len(row)==len(fields) and row[:6]==list(map(str,[arm,mode,shape,rate,seed,n])),row
                        data={k:int(v) for k,v in zip(fields[3:],row[3:])}
                        assert 0<data['grants']<=n and data['grants']+data['denies']==n
                        assert data['grant100']<=data['grants'] and data['elapsed']>0
                        assert (data['hold99']>0)==diag
                        assert all(data[k+'50']<=data[k+'99']<=data[k+'999'] for k in
                                   ('queue','service','total','granted','denied','wait','hold'))
                        writer.writerow(row)
                        f.flush()
                    print(name,block,mode,shape,flush=True)
    report(output,small)
def report(output,small=False):
    for name in ('timed','guards'):
        rows=list(csv.DictReader((output/(name+'.csv')).open()))
        count=1 if small else (2 if name=='guards' else 8)
        assert len(rows)==(4 if small else count*4*len(cases))
        with (output/(name+'-summary.csv')).open('w') as f:
            w=csv.writer(f,lineterminator='\n')
            metrics=fields[6:]
            w.writerow(['mode','shape','arm','forks']+metrics)
            for mode,shape,rate in cases:
                for arm in arms:
                    rs=[r for r in rows if (r['mode'],r['shape'],r['arm'])==(mode,shape,arm)]
                    if small and not rs: continue
                    assert len(rs)==count and len({r['seed'] for r in rs})==count
                    w.writerow([mode,shape,arm,count]+[statistics.median(int(r[k]) for r in rs) for k in metrics])
    (output/'report.md').write_text('## Scheduled pair admission\n\nAll measured forks drained and passed outcome and timing checks. See timed.csv and guards.csv for separate passes.\n')
if __name__=='__main__':
    if sys.argv[1]=='report': report(pathlib.Path(sys.argv[2]))
    else: launch(pathlib.Path(sys.argv[2]),sys.argv[3],sys.argv[1]=='smoke')
