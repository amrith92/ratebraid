from pathlib import Path
import sys
d=Path(sys.argv[1])
root=Path(sys.argv[2])
s=(root/'PackedLedger.java').read_text()
# Only a provisional candidate. Another home may still have the same key.
old='''                    chosenWord = word;
                    bestTag = code;'''
new='''                    chosenWord = word;
                    if (reserve != null) {
                        LONGS.getOpaque(keys.words, (int) (((long) candidate * keys.stride) >>> 6));
                    }
                    bestTag = code;'''
assert s.count(old)==1
(d/'PackedLedger.java').write_text(s.replace(old,new))
