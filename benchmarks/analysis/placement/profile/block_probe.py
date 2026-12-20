"""Generate a separate, untimed, scalar BLOCKED build. No hooks in the library."""
from pathlib import Path
import sys
dest = Path(sys.argv[1])
dest.mkdir()
code = Path("engine/core/src/main/java/io/ratebraid/core/PackedLedger.java").read_text()


def before(anchor, expr):
    global code
    assert code.count(anchor) == 1, anchor
    code = code.replace(anchor, expr + "\n        " + anchor)


before('return lines == null ? lanes[word] : lines.getLong(word << 3);',
       'BlockProbe.header(word >>> 3);')
before('lines.putLong(word << 3, value);', 'BlockProbe.header(word >>> 3);')
before('return payload == null ? fragments[i] : payload.getShort(blocked ? blockShort(i) : shortAt(i));',
       'BlockProbe.fragment(i);')
before('return blocked ? blockRow(payload, i) : payload.getLong(longAt(i));', 'BlockProbe.wide(i);')
before('long raw = times.get(i);', 'BlockProbe.wide(i);')
before('times.put(i, base & times.mask);', 'BlockProbe.wide(i);')
before('times.put(i, Math.max(0L, due(i, word) - base));', 'BlockProbe.wide(i);')
before('plane |= (long) payload.getInt(blockHigh(next)) << 32;', 'BlockProbe.floor(next);')
before('payload.putShort(blockShort(i), part);',
       'BlockProbe.store(i, n == WAYS && head < CACHED ? (i & -WAYS) + head : -1);')
# The direct tag byte is on the same line as the side nibble and the group descriptor.
(dest / 'PackedLedger.java').write_text(code)
