#!/usr/bin/env bash
set -eu
compile(){ java -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main "$@"; }
mkdir -p "$W/bin"
for pair in 'base ref' 'src paired';do
  set -- $pair
  for name in LifecycleExactTier IndexedOverflow;do
    path="$1/$name.java"; if [[ $name == LifecycleExactTier ]];then path=base/LifecycleExactTier.java;fi
    sed 's/ThreadLocalRandom.current().nextLong()/Seed.SALTS.nextLong()/g' "$path" > "$W/seed/$name.java"
  done
  opt=()
  if [[ $1 == src ]];then opt+=(src/CollisionReserve.java);fi
  compile -cp "$CP" -d "$W/$2" "$W"/seed/*.java bench/Seed.java "$1"/{RatebraidLimiter,PermitLedger}.java "${opt[@]}"
done
compile -cp "$W/classes:$CP" -d "$W/bin" bench/{Tag,Study,Size,Trial}.java
python3 - "$W" <<'PY'
from pathlib import Path
import sys,zipfile
p=Path(sys.argv[1])
with zipfile.ZipFile(p/'size.jar','w') as z:
 z.writestr('META-INF/MANIFEST.MF','Premain-Class: Size\n\n')
 z.write(p/'bin/Size.class','Size.class')
PY
