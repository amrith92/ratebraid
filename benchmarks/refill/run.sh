#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
dir=${1:-out}
mkdir "$dir"
mkdir -p build
core=../../core/src/main/java/io/ratebraid/core
if [[ -z "${CORE_CP:-}" ]]; then
  (cd ../.. && ./gradlew :core:classes)
  # Include the builder's runtime dependency as well as the compiled core.
  cache=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1/org.yaml/snakeyaml/2.2
  yaml=${SNAKEYAML_JAR:-$(find "$cache" -name snakeyaml-2.2.jar -print -quit)}
  test -f "$yaml"
  CORE_CP="../../core/build/classes/java/main:$yaml"
fi
# The old baseline needs two private one-cell methods. Extend a build-only copy.
sed '$d' "$core/LocalPermitEscrow.java" >build/LocalPermitEscrow.java
cat baseline.inc >>build/LocalPermitEscrow.java
java -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -cp "$CORE_CP" -d build \
  "$core/adaptive/RefillEntitlement.java" "$core/adaptive/ContinuousEntitlement.java" build/LocalPermitEscrow.java src/*.java
R=${REDIS_BIN:-/usr/bin}
base=${PORT:-19691}
dirpath=$(cd "$dir" && pwd)
"$R"/redis-server --port "$base" --bind 127.0.0.1 --save '' --appendonly no --dir "$dirpath" >"$dir/redis0.log" &
pid=$!
cleanup(){ kill "$pid" 2>/dev/null || true; wait "$pid" || true; }
trap cleanup EXIT
sleep 0.2
test "$("$R"/redis-cli -p "$base" info server | tr -d '\r' | sed -n 's/^process_id://p')" = "$pid"
for f in $(seq 1 "${FORKS:-5}");do
 dest="$dir/f$f"
 mkdir "$dest"
 java -cp "build:$CORE_CP" io.ratebraid.core.Drive "$base" "$dest" 1 "${WAVES:-240}" $((f*1000))
 echo "finished $dest"
done
