from pathlib import Path
import sys
d=Path('profile')/sys.argv[1]
d.mkdir(exist_ok=True)
s=Path(sys.argv[2]).read_text()
fields=['headerReads','headerWrites','routeDecodes','reserveReads','packedReads','packedWrites','baseMoves','slides','sweeps','tagScans','verifiedKeys','byteStores','rowStores']
def add(needle,code,count=1):
 global s
 assert s.count(needle)==count,needle
 s=s.replace(needle,needle+code)
add('final class PackedLedger {','\n    public static long '+','.join(fields)+';')
add('private long header(int word) {','headerReads++;')
add('private void header(int word, long value) {','headerWrites++;')
add('static int references(long word, int c) {','routeDecodes++;')
if 'if (counts[home' in s:
 s=s.replace('if (counts[home','reserveReads++;if (counts[home')
add('long get(int slot) {','packedReads++;',2 if 'class LineBits' in s else 1)
add('value |= words[index + 1] << (64 - offset);','packedReads++;')
add('void put(int slot, long value) {','packedReads++;packedWrites++;',2 if 'class LineBits' in s else 1)
add('int cut = 64 - offset;','packedReads++;packedWrites++;')
if 'private long slide(' in s:
 add('private long slide(int set, long word, long next) {','slides++;')
 add('for (int i = start; i < start + n; i++) {\n                if (due(i, word) < base) {','',1)
 s=s.replace('for (int i = start; i < start + n; i++) {\n                if (due(i, word) < base)', 'sweeps++;for (int i = start; i < start + n; i++) {\n                if (due(i, word) < base)')
add('private long moveBase(int set, long word, long base) {','baseMoves++;')
add('long repeated = (tag & 255) * ONES;','tagScans++;')
add('while (candidates != 0) {','verifiedKeys++;')
if 'void fixedRow(' in s:
 add('void fixedRow(int i, long tag, long time) {','byteStores++;rowStores++;')
 add('int bitOffset = (int) bit & 63;','packedReads+=2;packedWrites+=2;',1)
 add('if (bitOffset > 47) {','packedWrites++;')
(d/'PackedLedger.java').write_text(s)
s=Path('bench/Measured.java').read_text()
s=s.replace('long startCpu=','''var klass=Class.forName("io.ratebraid.core.PackedLedger");
        var columns="'''+','.join(fields)+'''".split(",");
        for(String col:columns){var f=klass.getDeclaredField(col);f.setAccessible(true);f.setLong(null,0);}
        long startCpu=''')
s=s.replace('        Arrays.sort(lat);','''        try(var w=new java.io.PrintWriter(args[4])){
            w.println("metric,count,per_call");
            for(String col:columns){var f=klass.getDeclaredField(col);f.setAccessible(true);long x=f.getLong(null);w.println(col+","+x+","+(double)x/(k+retries));}
        }
        Arrays.sort(lat);''')
(d/'Measured.java').write_text(s)
