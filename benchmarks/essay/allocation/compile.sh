#!/usr/bin/env bash
set -eu
: "${WORK:?set WORK to the build directory}"
: "${CORE_CP:?point CORE_CP at Ratebraid and its dependencies}"
mkdir -p "$WORK/bin"
java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -d "$WORK/bin" -cp "$CORE_CP" ../matched/src/Size.java *.java
python3 - "$WORK" <<'PY'
import sys,zipfile
from pathlib import Path
w=Path(sys.argv[1])
with zipfile.ZipFile(w/'size.jar','w') as z:
 z.writestr('META-INF/MANIFEST.MF','Premain-Class: Size\n\n')
 z.write(w/'bin/Size.class','Size.class')
PY
