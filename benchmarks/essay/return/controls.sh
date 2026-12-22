#!/usr/bin/env bash
# New JVMs with no extra account offers between scored calls.
set -eu
for kind in reserve diagnostic;do
  export OVERLAY="$WORK/$kind"
  source=Replay.java
  if [[ $kind == reserve ]];then source="$WORK/side/Replay.java";fi
  sed -e 's/public class Replay/public class Plain/' -e 's/if(live\[i\]) {/if(false) {/' -e 's/else if((i \& 63) == 0)/else if(false)/' "$source" > "$WORK/Plain.java"
  java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -d "$OVERLAY" -cp "$OVERLAY:$WORK/bin:$CORE_CP" "$WORK/Plain.java"
  for seed in 17 31 73;do
    bash run.sh -DsaltSeed=$seed Plain 1000000 4 > "raw/plain-$seed-$kind.csv"
  done
done
