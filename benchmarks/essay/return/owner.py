"""Single-caller, fixed policy. Keep the exact copy authoritative until displaced."""
from pathlib import Path
import sys
out=Path(sys.argv[1])
p=out/'IndexedOverflow.java'
s=p.read_text().replace('    boolean owes(','''    boolean owns(long key) {
        int slot = fingerprint(key) & 127;
        return until[slot] != 0 && keys[slot] == key;
    }
    boolean owes(''').replace('hints[slot] != (code & 0xffffff) ||', '(!owns(key) && hints[slot] != (code & 0xffffff)) ||')
p.write_text(s)
p=out/'PermitLedger.java'
s=p.read_text()
a='        long tat;\n        int residue = 0;'
assert s.count(a)==1
s=s.replace(a,'''        if (fine instanceof IndexedOverflow side && side.owns(key)) {
            if (fixedInitialDebt != 0 || fixedCap != FixedPointQuota.ONE) throw new AssertionError();
            if (side.owes(key, side.fingerprint(key), fixedNow, fixedRemainder)) return Long.MAX_VALUE;
            probe.fixedNextTat = fixedNow + FixedPointQuota.ONE;
            probe.fixedNextResidue = (int) fixedRemainder;
            probe.slot = -1;
            return 0;
        }
'''+a)
a='        if (lifecycle.segmented() || fine instanceof IndexedOverflow) {'
assert s.count(a)==1
s=s.replace(a,'''        if (fine instanceof IndexedOverflow side && side.owns(key)) {
            if (!side.reserve(key, side.fingerprint(key), next, residue, fixedNow, fixedRemainder))
                throw new AssertionError();
            return;
        }
'''+a)
p.write_text(s)
