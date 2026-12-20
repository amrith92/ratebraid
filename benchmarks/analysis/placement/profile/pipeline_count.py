"""Generate an instrumented scalar build outside the product source tree."""
from pathlib import Path
import sys

dest = Path(sys.argv[1])
dest.mkdir()
src = Path("engine/core/src/main/java/io/ratebraid/core/PackedLedger.java")
ledger = (Path(sys.argv[2]) if len(sys.argv) > 2 else src).read_text()
fields = ["reads", "matchedRoutes", "savedReads", "savedWithLaterMatch",
          "reloadedAfterSlide", "fullCacheUpdates", "pairedStores", "sameLineStores",
          "nextInVictimLine", "secondaryReads"]
def edit(anchor, replacement):
    global ledger
    assert ledger.count(anchor) == 1, anchor
    ledger = ledger.replace(anchor, replacement)

edit("final class PackedLedger {", "final class PackedLedger {\n    static long " +
     ",".join(fields) + ";")
edit("int nextIndex;", "int nextIndex; long routeAtRead;")
edit("int index = match(set, code, lengthOf(word));",
     "matchedRoutes++; int index = match(set, code, lengthOf(word));")
read_marker = """reads++;
                        if (choice >= 2) secondaryReads++;
                        p.routeAtRead = matchedRoutes;
                        if (longAt(best) / 64 == longAt(next) / 64) nextInVictimLine++;
                        p.nextTime = row(next);"""
if len(sys.argv) == 2:
    read_marker = read_marker.replace("choice >=", "c >=").replace("longAt(best)", "longAt(candidate)")
# The multi-request path also reads the successor. Instrument Local.two only.
head, anchor, tail = ledger.partition("    private final class Local {")
assert anchor and tail.count("p.nextTime = row(next);") == 1
ledger = head + anchor + tail.replace("p.nextTime = row(next);", read_marker)
edit("long value = saved ? p.nextTime : row(next);", """fullCacheUpdates++;
                if (saved) {
                    savedReads++;
                    if (matchedRoutes > p.routeAtRead) savedWithLaterMatch++;
                } else if (p.insert && p.replace && p.time - (p.descriptor & BASE) > times.mask) {
                    reloadedAfterSlide++;
                }
                long value = saved ? p.nextTime : row(next);""")
edit("payload.putShort(shortAt(i), part);", """pairedStores++;
                if (longAt(i) / 64 == shortAt(i) / 64) sameLineStores++;
                payload.putShort(shortAt(i), part);""")
(dest / "PackedLedger.java").write_text(ledger)
driver = Path("bench/Measured.java").read_text()
assert driver.count("long startCpu=") == 1 and driver.count("        Arrays.sort(lat);") == 1
driver = driver.replace("long startCpu=", """var cls=Class.forName("io.ratebraid.core.PackedLedger");
        var columns="%s".split(",");
        for (String name:columns) {
            var field=cls.getDeclaredField(name);
            field.setAccessible(true);
            field.setLong(null, 0);
        }
        long startCpu=""" % ",".join(fields))
driver = driver.replace("        Arrays.sort(lat);", """        try (var out=new java.io.PrintWriter(args[4])) {
            out.println("metric,count");
            for (String name:columns) {
                var field=cls.getDeclaredField(name);
                field.setAccessible(true);
                out.println(name+","+field.getLong(null));
            }
        }
        Arrays.sort(lat);""")
(dest / "Measured.java").write_text(driver)
