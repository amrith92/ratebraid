"""Generate a table-free 40-byte layout in a diagnostic build only."""
from pathlib import Path
import sys
src = Path("engine/core/src/main/java/io/ratebraid/core/PackedLedger.java")
d = Path(sys.argv[1])
d.mkdir()
s = src.read_text()
i = s.index("    // Five 64-byte lines hold")
j = s.index("    static class Bits {",i)
# Two long fields, four shorts, two long fields per block. Eight
# consecutive blocks span five cache lines, like the main build.
s = s[:i]+"""    static int longAt(int i) {
        return (i << 3) + (((i + 2) & -4) << 1);
    }

    static int shortAt(int i) {
        return (i & -4) * 10 + 16 + ((i & 3) << 1);
    }

"""+s[j:]
(d/"PackedLedger.java").write_text(s)
