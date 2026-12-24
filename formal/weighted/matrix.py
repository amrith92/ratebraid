"""Check additional per-shard accounting for 64 sizes and three epochs per home."""
import sys
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

source = Path(sys.argv[2]).resolve()
jar = Path(sys.argv[1]).resolve()
s = (source / 'Distributed.tla').read_text()
def replace(before, after):
    global s
    assert s.count(before) == 1, before
    s = s.replace(before, after)
replace("VARIABLES free", "VARIABLES Initial, Move, free")
replace("Initial == <<3,4>>", "")
replace("Move == <<1,1>>", "")
replace("Init ==", r"""Init ==
    /\ Initial \in (2..5) \X (2..5)
    /\ Move \in (1..2) \X (1..2)""")
replace("generation[n] < 2", "generation[n] < 3")
replace("Next ==", "Actions ==")
replace("Flight ==", r"""Next == Actions /\ UNCHANGED <<Initial,Move>>
Flight ==""")
with TemporaryDirectory() as d:
    p = Path(d)
    (p / 'Distributed.tla').write_text(s)
    (p / 'Distributed.cfg').write_text((source / 'Distributed.cfg').read_text())
    subprocess.run(['java','-Xmx1024m','-XX:+UseParallelGC','-cp',str(jar),'tlc2.TLC',
                    '-workers','3','Distributed'], cwd=d, check=True)
