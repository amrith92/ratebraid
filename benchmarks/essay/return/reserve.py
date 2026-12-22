"""Variant run only with the 256-bucket 1M diagnostic. One exact slot per hint."""
import sys
from pathlib import Path
out=Path(sys.argv[1])
def patch(a,b):
    global s
    assert s.count(a)==1,a
    s=s.replace(a,b)
p=out/'IndexedOverflow.java'
s=p.read_text()
patch('    private long origin;', '''    private long origin;
    private final int[] hints = new int[128];
    private final long[] keys = new long[128], until = new long[128];

    // This driver uses exactly 1/64 permit/s. Its fractional ticks are exact.
    private long ticksAt(long time, long residue) {
        if (buckets() != 256 || time < 0 || time >= (1L << 40)
                || residue % QUANTUM != 0) throw new AssertionError();
        return 256 * time + residue / QUANTUM;
    }
    void remember(int code) {
        hints[code & 127] = code & 0xffffff;
    }
    boolean owes(long key, int code, long now, long part) {
        int slot = code & 127;
        return keys[slot] == key && until[slot] > ticksAt(now, part);
    }
    boolean reserve(long key, int code, long deadline, int residue, long now, long part) {
        int slot = code & 127;
        if (hints[slot] != (code & 0xffffff) || until[slot] > ticksAt(now, part)) return false;
        until[slot] = ticksAt(deadline, residue);
        keys[slot] = key;
        Trace.promotions++;
        return true;
    }''')
p.write_text(s)
p=out/'PermitLedger.java'
s=p.read_text()
patch('if (fine != null && Trace.ROLL)', 'if (fine != null)')
patch('int i = fine.lookup(code);','''var side = (IndexedOverflow) fine;
                    if (side.owes(key, code, fixedNow, fixedRemainder)) return Long.MAX_VALUE;
                    int i = fine.lookup(code);''')
patch('Trace.reason |= 1;', '{ Trace.reason |= 1; side.remember(code); }')
patch('if (fine == null || !fine.append(','''if (fine instanceof IndexedOverflow side && side.reserve(key, side.fingerprint(key),
                            next, residue, fixedNow, fixedRemainder)) return;
                    if (fine == null || !fine.append(''')
p.write_text(s)
p=Path('Trace.java')
(out/p).write_text(p.read_text().replace('long spills,','long promotions, spills,'))
p=Path('Replay.java')
(out/p).write_text(p.read_text().replace('Tag.slots(n)','1135408').replace('pool,bytes','pool,promotions,bytes')
    .replace('Trace.spills =','Trace.promotions = Trace.spills =').replace('%d%n','%d,%d%n')
    .replace('Trace.pool, Size.of(gate)','Trace.pool, Trace.promotions, Size.of(gate)'))
