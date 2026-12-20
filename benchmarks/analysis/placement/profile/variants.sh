set -euo pipefail
for mode in overlap colocated;do
    mkdir -p "$mode"
    python3 - "$mode" <<'PY'
from pathlib import Path
import sys
mode=sys.argv[1]
s=Path('engine/core/src/main/java/io/ratebraid/core/OwnedAdmission.java').read_text()
key='layout == Layout.PIPELINED'
assert s.count(key)==2
before,between,after=s.split(key)
Path(mode,'OwnedAdmission.java').write_text(before+('false' if mode=='overlap' else key)+between+('false' if mode=='colocated' else key)+after)
PY
    java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d "$mode" "$mode"/OwnedAdmission.java
done
