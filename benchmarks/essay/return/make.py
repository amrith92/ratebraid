"""Build source overlays in a scratch folder. Never patch the installed library."""
from pathlib import Path
import sys
src,base,out=map(Path,sys.argv[1:])
out.mkdir(exist_ok=True)
def replace(a,b):
    global s
    assert s.count(a)==1, a
    s=s.replace(a,b)
for name in ['IndexedOverflow.java','LifecycleExactTier.java','PermitLedger.java']:
    s=((base if name.startswith('Lifecycle') else src)/name).read_text()
    s=s.replace('ThreadLocalRandom.current().nextLong()', 'Trace.salts.nextLong()')
    if name.startswith('Indexed'):
        x='if (n == 8 * LANES || arena.first == 0) {'
        replace(x,x+' if (n == 8 * LANES) Trace.full++; else Trace.pool++;')
    if name.startswith('Permit'):
        x='if (fixedNow >= FixedPointQuota.MAX) {'
        replace(x,x+' if (fine != null && Trace.ROLL) throw new IllegalStateException("outside experiment");')
        replace('int code = fine.fingerprint(key);','''long window = fixedNow / FixedPointQuota.ONE;
                    int code = fine.fingerprint(Trace.adjust(key, window));''')
        replace('int i = fine.lookup(code);','''int i = fine.lookup(code);
                    if (Trace.ROLL && window > 0) {
                        int j = fine.lookup(fine.fingerprint(Trace.adjust(key, window - 1)));
                        if (j != 0 && (i == 0 || earlier(fine.deadline(i), fine.residue(i),
                                fine.deadline(j), fine.residue(j)))) i = j;
                    }
                    if (i != 0 && earlier(fixedNow, (int) fixedRemainder, fine.deadline(i), fine.residue(i))) Trace.reason |= 1;
                    if (bank != null && earlier(fixedNow, (int) fixedRemainder, bank.deadline(), bank.residue())) Trace.reason |= 2;''')
        replace(': fine.fingerprint(key), next,',': fine.fingerprint(Trace.adjust(key, fixedNow / FixedPointQuota.ONE)), next,')
        replace('rotating.spill(key, fixedNow, fixedRemainder);','Trace.spills++; rotating.spill(key, fixedNow, fixedRemainder);')
    (out/name).write_text(s)
