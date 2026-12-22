#!/usr/bin/env bash
set -eu
opens=()
for p in java.lang java.lang.ref java.util java.util.concurrent java.util.concurrent.atomic java.util.concurrent.locks java.time java.lang.invoke java.math java.io java.security;do
  opens+=(--add-opens=java.base/$p=ALL-UNNAMED)
done
exec java -XX:ActiveProcessorCount=1 -XX:+UseSerialGC -Xms128m -Xmx2350m -javaagent:"$WORK/size.jar" "${opens[@]}" -cp "${OVERLAY:-$WORK/bin}:$WORK/bin:$CORE_CP" "$@"
