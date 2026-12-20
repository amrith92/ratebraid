#!/usr/bin/env bash
# Run on an otherwise idle Linux machine with a JDK 21 and >= 8 GB available RAM.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
work=${WORK:?set WORK to a writable directory}
mkdir -p "$work"/{bin,out}
cd "$work"
cp "$here/../placement/bench/dependencies.sha256" .
bash "$here/../placement/bench/fetch.sh"
find "$root"/{api,core}/src/main/java -name '*.java' >sources
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -cp "$(printf '%s:' lib/*.jar)" \
    -d bin @sources "$here"/*.java
jvm=(taskset -c "${CORE:-0}" java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xms200m -Xmx5g -Xmn128m)
cell(){
    local out=out/$1-$2-$3-$4
    "${jvm[@]}" -cp 'bin:lib/*' Scale "$@" >"$out.csv" 2>"$out.err"
}
for n in 1000000 10000000 100000000; do
    methods="ring packed"
    churn=1000000
    if ((n<100000000)); then methods="$methods map sketch12.77"; else churn=10000000; fi
    if ((n==1000000)); then methods="$methods bucket lru sketch4 sketch24"; fi
    for s in 1 60 3600 86400; do
        for m in $methods; do cell "$m" "$n" "$s" "$churn"; done
    done
done
for m in WORDS BLOCKED sketch12.77; do cell "$m" 100000000 86400 10000000; done
: >footprint.csv
for n in 1000000 10000000 100000000; do
    methods="ring sketch12.77"
    if ((n==1000000)); then methods="$methods lru sketch4 sketch24 bucket"; fi
    if ((n!=100000000)); then methods="$methods map"; else methods="$methods BLOCKED WORDS"; fi
    for m in $methods packed; do
        periods=86400
        if [[ $m == packed ]]; then periods="1 60 3600 86400"; fi
        for s in $periods; do
            "${jvm[@]}" -XX:TLABSize=4096 -XX:-ResizeTLAB -cp 'bin:lib/*' Footprint "$m" "$n" "$s" >>footprint.csv
        done
    done
done
"${jvm[@]}" -cp 'bin:lib/*' Goodput 100000000 BLOCKED >final.csv
for limit in 2000000 -1; do
    "${jvm[@]}" -cp 'bin:lib/*' Headroom "$limit" >"stock-$limit.csv"
done
python3 "$here/summarize.py" .
