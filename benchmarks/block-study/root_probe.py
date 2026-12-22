"""Disposable root-only timing and worker stall injection for the staged study."""
from pathlib import Path
import sys

s = Path(sys.argv[1]).read_text()


def replace(old, new):
    global s
    assert s.count(old) == 1, old
    s = s.replace(old, new)


replace("            acquireStage(root.ledger);", """            long[] guard = GuardProbe.clock();
            guard[0] = System.nanoTime();
            acquireStage(root.ledger);
            guard[1] = System.nanoTime();""")
replace("                root.ledger.lock.unlock();", """                guard[2] = System.nanoTime();
                root.ledger.lock.unlock();""")
# For the old lock order include retries in time to the final acquisition.
replace("        acquireTargets(targets, count);\n        PermitLedger previous;",
        "        GuardProbe.clock()[0] = System.nanoTime();\n        acquireTargets(targets, count);\n        PermitLedger previous;")
start = s.index("    private static void acquireTargets")
end = s.index("    // One immutable rank",start)
body = s[start:end]
assert body.count("ledger.acquireComposite();") == 2 and body.count("ledger.lock.unlock();") == 1
body = body.replace("ledger.acquireComposite();",
                    "ledger.acquireComposite(); if (targets[i].stripe < 0) GuardProbe.clock()[1] = System.nanoTime();")
body = body.replace("ledger.lock.unlock();",
                    "if (targets[i].stripe < 0) GuardProbe.clock()[2] = System.nanoTime(); ledger.lock.unlock();")
s = s[:start] + body + s[end:]
# Pause immediately before the first keyed write, once per armed request.
replace("                        target.ledger.commit(target.key, target.probe);\n                    }\n                }\n                if (workspace.alternative)",
        """                        if (target.stripe >= 0) GuardProbe.stall();
                        target.ledger.commit(target.key, target.probe);
                    }
                }
                if (workspace.alternative)""")
replace("                        t.ledger.commit(t.key, t.probe);",
        "                        GuardProbe.stall();\n                        t.ledger.commit(t.key, t.probe);")
Path(sys.argv[2]).write_text(s)
