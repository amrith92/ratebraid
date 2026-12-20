"""Read only after both homes, when the route summary is nonempty."""
from pathlib import Path
import sys

d = Path(sys.argv[1])
d.mkdir()
s = Path("engine/core/src/main/java/io/ratebraid/core/PackedLedger.java").read_text()
first = s.index("                    // Start the next head load")
last = s.index("                        p.nextIndex = next;",first)
last = s.index("                    }",last)+len("                    }")
s = s[:first].rstrip()+s[last:]
needle = "            boolean extended = ((left | right) & ROUTE_FIELDS) != 0;"
assert s.count(needle) == 1
s = s.replace(needle,needle+"\n            p.nextIndex = -1;")
needle = "                boolean check = c < 2 || (extended && references(src, c) != 0);"
assert s.count(needle) == 1
s = s.replace(needle,"""                // At c == 2 a primary winner is final unless a resident is found.
                // An empty route summary already broke the loop. Nonempty can overpredict.
                if (overlap && c == 2 && best >= 0 && lengthOf(chosenWord) == WAYS
                        && headOf(chosenWord) < CACHED
                        && now + cost - (chosenWord & BASE) <= times.mask) {
                    int next = (best & -WAYS) + ((headOf(chosenWord) + 1) & 31);
                    p.nextTime = row(next);
                    p.nextIndex = next;
                }
"""+needle)
(d/"PackedLedger.java").write_text(s)
