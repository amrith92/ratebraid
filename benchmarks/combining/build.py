"""Compile three timing variants and three separate diagnostic overlays."""
from pathlib import Path
import subprocess as sp
import sys
import tempfile

out=Path(sys.argv[1]).resolve()
here=Path(__file__).resolve().parent
source='core/src/main/java/io/ratebraid/core/RatebraidLimiter.java'
out.mkdir(exist_ok=True)
jar=out/'base.jar'
if not jar.is_file():
    raise SystemExit('supply base.jar from the unmodified baseline')

def replace(s,old,new):
    if s.count(old)!=1:
        raise ValueError('unexpected source at '+old)
    return s.replace(old,new)

def compile_case(name,src):
    path=out/name
    path.mkdir(exist_ok=True)
    f=path/'RatebraidLimiter.java'
    f.write_text(src)
    sp.run(['javac','--release','17','-proc:none','-cp',f'{out}/classes:{jar}','-d',str(path),str(f)],check=True)

sp.run(['javac','--release','17','-proc:none','-cp',str(jar),'-d',str(out/'classes'),str(here/'PlacementTrial.java')],check=True)
original=(here.parents[1]/source).read_text()
with tempfile.TemporaryDirectory() as tmp:
    copy=Path(tmp)/source
    copy.parent.mkdir(parents=True)
    copy.write_text(original)
    sp.run(['git','apply','--no-index',str(here/'combine.patch')],cwd=tmp,check=True)
    combined=copy.read_text()

# The control differs from the unmodified limiter only at route acquisition.
wait=combined[combined.index('    private static boolean tryRoute'):combined.index('    private static final int SLOTS')]
control=replace(original,'            a.ledger.acquireRoutePair();',
                '''            if (!tryRoute(a.ledger)) {
                a.ledger.lock.lock();
            }''')
marker='    private static void acquireTargets('
control=replace(control,marker,wait+marker)
for arm,source_text in [('base',original),('spin',control),('combine',combined)]:
    compile_case(arm,source_text)
    needle='            acquireTargets(targets, 2);\n        }\n        try {'
    diag=replace(source_text,needle,needle+'\n            PlacementTrial.tenure();')
    if arm=='combine':
        diag=replace(diag,'                        result = decidePair(route, key, route.sampled, route.epoch);',
                     '''                        PlacementTrial.assisted++;
                        result = decidePair(route, key, route.sampled, route.epoch);''')
        diag=replace(diag,'                    result = FALLBACK;',
                     '                    PlacementTrial.busy++;\n                    result = FALLBACK;')
    compile_case('diag-'+arm,diag)
