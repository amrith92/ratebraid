"""Instrument only the non-escrow composition path in a disposable copy."""
from pathlib import Path
import sys

s = Path(sys.argv[1]).read_text()
a = "        acquireTargets(targets, count);\n        PermitLedger previous;"
assert s.count(a) == 1
s = s.replace(a, """        long[] probeClock = GuardProbe.clock();
        probeClock[0] = System.nanoTime();
        acquireTargets(targets, count);
        probeClock[1] = System.nanoTime();
        PermitLedger previous;""")
a = "            releaseTargets(targets, count);\n        }\n        record(retry,"
assert s.count(a) == 1
s = s.replace(a, "            probeClock[2] = System.nanoTime();\n" + a)
Path(sys.argv[2]).write_text(s)
