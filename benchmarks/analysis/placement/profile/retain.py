from pathlib import Path
import sys
d=Path(sys.argv[1])
root=Path(sys.argv[2])
s=(root/'PackedLedger.java').read_text()
def edit(before,after):
    global s
    assert s.count(before)==1
    s=s.replace(before,after)
# Use the value only on a fresh selected row with no intervening sweep.
edit('long tag, time, descriptor;', 'long tag, time, descriptor, firstWord;')
edit('                    chosenWord = word;', '''                    chosenWord = word;
                    if (reserve != null && keys.width == 34 && times.width == 47) {
                        p.firstWord = keys.words[(int) (((long) candidate * 81) >>> 6)];
                    }''')
edit('        void fixedRow(int i, long tag, long time) {','''        void fixedRow(int i, long tag, long time) {
            fixedRow(i, tag, time, keys.words[(int) (((long) i * 81) >>> 6)]);
        }

        void fixedRow(int i, long tag, long time, long firstWord) {''')
edit('rows[word] = (rows[word] & mask) | (low << bitOffset);','rows[word] = (firstWord & mask) | (low << bitOffset);')
edit('                fixedRow(i, p.tag, encoded);','''                // An origin advance can rewrite adjacent rows. Read again on
                // any advance or matched renewal, even when a sweep was skipped.
                if (p.insert && base == (p.descriptor & BASE)) {
                    fixedRow(i, p.tag, encoded, p.firstWord);
                } else {
                    fixedRow(i, p.tag, encoded);
                }''')
(d/'PackedLedger.java').write_text(s)
