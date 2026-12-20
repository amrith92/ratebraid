"""Extend the untimed BLOCKED address hooks. No changes to production classes."""
from pathlib import Path
import runpy
import sys

runpy.run_path(str(Path(__file__).with_name("block_probe.py")))
p = Path(sys.argv[1]) / "PackedLedger.java"
s = p.read_text().replace("BlockProbe.", "RouteProbe.")
for match, hook in [
    ("int pending = (int) left & routeMask((int) a);",
     "if (slot >= 0 && pending == 0 && left >= 0) RouteProbe.skip++;"),
    ("int scan(long payload, int home) {", "RouteProbe.reserveScans++;"),
    ("private boolean sharedRoute(int set, int victim, int c, int bit) {", "RouteProbe.retired++;"),
]:
    assert s.count(match) == 1
    s = s.replace(match, match + "\n            " + hook)
p.write_text(s)
# Observe scan comparisons and the same scans truncated after the highest
# slot ever written. The latter is a counterfactual, never used for decisions.
s = p.read_text()
anchor = "if (rows[i] == payload && rows[i + 1] != 0) {"
assert s.count(anchor) == 1
s = s.replace(anchor, """RouteProbe.examined++;
                if (i < RouteProbe.end[home >>> 9]) RouteProbe.bounded++;
                """ + anchor)
needle = "long key = rows[i];"
if needle in s:
    assert s.count(needle) == 1
    s = s.replace(needle, """RouteProbe.examined++;
                    if (i < RouteProbe.end[home >>> 9]) RouteProbe.bounded++;
                    """ + needle)
    anchor = "rows[i] = routes == null ? payload : payload | Long.MIN_VALUE;"
else:
    anchor = "rows[i] = payload;"
assert s.count(anchor) == 1
s = s.replace(anchor, "RouteProbe.end[home >>> 9] = Math.max(RouteProbe.end[home >>> 9], i + 2);\n                " + anchor)
p.write_text(s)
