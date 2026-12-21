"""Matched timing and diagnostic forks. Run on Linux from the prepared payload folder."""
import csv
import itertools
import os
from pathlib import Path
import random
import subprocess as sp
import sys


def layout():
    usable = os.sched_getaffinity(0)
    sockets = {}
    for line in sp.check_output(['lscpu','-p=CPU,CORE,SOCKET'],text=True).splitlines():
        if line.startswith('#'):
            continue
        cpu,core,socket = map(int,line.split(','))
        if cpu in usable:
            sockets.setdefault(socket,{}).setdefault(core,cpu)
    groups = [list(v.values()) for k,v in sorted(sockets.items()) if len(v)>=6]
    if len(groups)!=2:
        raise ValueError('need two sockets of at least six physical cores each')
    return groups


def cases(local):
    if local:
        return [(w,'guest',s,0) for w in (4,8) for s in
                ('funded','skewed','writer','diag','diag-writer','adversarial')]
    result = []
    for place in ['one','split']:
        result += [(4,place,s,0) for s in ('funded','balanced','skewed','bursty','adversarial','rotating',
                                           'writer','diag','diag-writer')]
        result += [(4,place,'balanced',120000),(4,place,'rotating',960000)]
        result += [(6,place,s,0) for s in ('funded','skewed','writer','diag')]
    result += [(8,'split',s,0) for s in ('funded','skewed','diag','writer')]
    return result


def assignment(groups,n,place,b):
    if place=='guest':
        return list(range(1,n+1)),[0]*n
    first = b%2
    sockets = [first]*n if place=='one' else [first]*(n//2)+[1-first]*(n//2)
    cpus = []
    for i in range(2):
        bank = groups[i]
        span = sockets.count(i)
        if span:
            start = (b//2*2)%len(bank)
            cpus += (bank+bank)[start:start+span]
    if first==1 and place=='split':
        cpus = cpus[n//2:]+cpus[:n//2]
    assert len(set(cpus))==n and all(cpu in groups[s] for cpu,s in zip(cpus,sockets))
    return cpus,sockets


def run(folder,local,blocks):
    groups = [] if local else layout()
    folder.mkdir(exist_ok=False)
    rng = random.Random(412)
    scenarios = cases(local)
    orders = list(itertools.permutations(['base','spin','combine']))
    # For each shape, match arm order across placements within a block.
    per_shape = {}
    for n,_,shape,offer in scenarios:
        key=n,shape,offer
        if key not in per_shape:
            per_shape[key]=rng.sample(orders,len(orders))
    with (folder/'trials.csv').open('w') as output:
        writer = None
        for b in range(blocks):
            rng.shuffle(scenarios)
            for n,place,shape,offer in scenarios:
                diag = shape.startswith('diag')
                workload = {'diag':'funded','diag-writer':'writer'}.get(shape,shape)
                cpus,sockets=assignment(groups,n,place,b)
                affinity=','.join(map(str,cpus))
                for arm in per_shape[n,shape,offer][b%6]:
                    variant=('diag-' if diag else '')+arm
                    tag=f'{n}-{place}-{shape}-{offer}-{b}-{arm}'
                    print(tag,flush=True)
                    cmd=['taskset','-c',affinity,'java','-Xms512m','-Xmx512m','-XX:+UseSerialGC',
                         '-XX:-UsePerfData','-cp',f'{variant}:classes:base.jar','io.ratebraid.core.PlacementTrial',
                         affinity,workload,str(offer),','.join(map(str,sockets)),str(diag).lower()]
                    raw=sp.check_output(cmd,text=True,timeout=90)
                    (folder/(tag+'.csv')).write_text(raw)
                    row,=csv.DictReader(raw.splitlines())
                    assert int(row['calls'])==sum(map(int,row['workers'].split('/')))
                    if place!='split':
                        assert int(row['remote'])==0
                    if arm!='combine':
                        assert int(row['assisted'])==int(row['busy'])==0
                    record=dict(n=n,place=place,shape=shape,offer=offer,block=b,arm=arm,
                                cpus=affinity,sockets=','.join(map(str,sockets)),**row)
                    if writer is None:
                        writer=csv.DictWriter(output,fieldnames=record)
                        writer.writeheader()
                    writer.writerow(record)
                    output.flush()


if __name__=='__main__':
    if sys.argv[2] not in ('guest','dedicated'):
        raise ValueError('expected guest or dedicated')
    run(Path(sys.argv[1]),sys.argv[2]=='guest',int(sys.argv[3]))
