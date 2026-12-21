"""Fault injection. Each change must be rejected by the independent checker."""
import verify, tempfile
from pathlib import Path
from shutil import copyfile
p=verify.root/'new/traces/integrated-8-50-104729-MIGRATING.bin'
base=verify.root
verify.check(p)
def replace_first(folder, predicate, change):
    target=verify.root/folder/(p.stem+'.txt')
    lines=target.read_text().splitlines()
    for i,l in enumerate(lines):
        r=l.split()
        if predicate(r):
            change(r)
            lines[i]=' '.join(r)
            target.write_text('\n'.join(lines)+'\n')
            return
    raise ValueError('missing case')
def change_at(k,value):
    return lambda r:r.__setitem__(k,value)
for name,folder,choose,mutate in [
 ('seed unearned credit','plan',lambda r:r[0]=='-1',change_at(2,'1')),
 ('assign excess rate','plan',lambda r:r[0]=='-1',change_at(4,str(10**14))),
 ('overlap blocks','cert',lambda r:r[:2]==['W','0'],change_at(2,'1')),
 ('inflate lower bound','cert',lambda r:r[:2]==['R','1'],change_at(3,'100000')),
 ('forge private partition','cert',lambda r:r[0]=='P',change_at(4,'99999')),
 ('erase all peak windows','cert',lambda r:r[:2]==['W','0'],lambda r:r.__setitem__(slice(6,None),['-1']*(len(r)-6)))]:
    with tempfile.TemporaryDirectory() as tmp:
        verify.root=Path(tmp)
        for f in ('cert','plan'):
            (verify.root/f).mkdir()
            q=Path(f)/(p.stem+'.txt')
            copyfile(base/q,verify.root/q)
        replace_first(folder,choose,mutate)
        try:verify.check(p)
        except AssertionError: print('Detected',name)
        else:raise RuntimeError('undetected '+name)
verify.root=base
