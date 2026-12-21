"""Build the experimental overlay and two separate instrumented classpaths."""
import pathlib, subprocess, sys
p=pathlib.Path(sys.argv[1]).resolve()
a=pathlib.Path(__file__).resolve().parent
core=pathlib.Path('core/src/main/java/io/ratebraid/core')
def run(*cmd,**kw):
    subprocess.run(cmd,check=True,**kw)
def compile_to(dst,*src):
    run('javac','-proc:none','--release','17','-cp',str(p/'classes')+':'+str(p/'base.jar'),'-d',p/dst,*src)
def edit(s,before,after):
    assert s.count(before)==1,before
    return s.replace(before,after)
compile_to('classes',a/'OpenPairs.java',a/'SplitCheck.java')
for name in ['base','split']:
    dst=p/name
    (dst/core).mkdir(exist_ok=True,parents=True)
    for file in ['PermitLedger.java','RatebraidLimiter.java']:
        (dst/core/file).write_bytes((core/file).read_bytes())
    if name=='split':
        run('git','apply','--no-index',a/'split.patch',cwd=dst)
    files=list((dst/core).glob('*.java'))
    compile_to(name,*files)
    f=dst/core/'RatebraidLimiter.java'
    s=f.read_text()
    i=s.index('    private long checkIncrementalPair(')
    j=s.index('        if (retry == LocalPermitEscrow.NEED_GLOBAL)',i)
    t=edit(s[i:j],'            escrow.lockWorker(worker);','''            var trace = OpenPairs.CLOCK.get();
            trace.begin();
            escrow.lockWorker(worker);
            trace.enter();''')
    t=edit(t,'                escrow.unlockWorker(worker);','                trace.leave();\n                escrow.unlockWorker(worker);')
    s=s[:i]+t+s[j:]
    i=s.index('    private long checkPair(')
    j=s.index('    private static void acquireTargets(',i)
    t=edit(s[i:j],'        long retry;', '''        long retry;
        var trace = OpenPairs.CLOCK.get();
        trace.begin();''')
    t=edit(t,'            acquireTargets(targets, 2);\n        }','            acquireTargets(targets, 2);\n        }\n        trace.enter();')
    t=edit(t,'        } finally {\n            '+('if (split)' if name=='split' else 'b.ledger.lock.unlock()'),
           '        } finally {\n            trace.leave();\n            '+('if (split)' if name=='split' else 'b.ledger.lock.unlock()'))
    diag=p/('diag-'+name)
    diag.mkdir(exist_ok=True)
    (diag/core).mkdir(exist_ok=True,parents=True)
    patch=diag/core/f.name
    patch.write_text(s[:i]+t+s[j:])
    compile_to('diag-'+name,patch,dst/core/'PermitLedger.java')
