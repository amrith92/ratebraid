#!/usr/bin/env bash
# Use a full JDK 21. Only prepare and the public Twitter study download inputs.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work="$here/out"
ab="$work/ab"
lib="$work/lib"
core="$lib/ratebraid-core-1.1.0.jar"
cp="$work/classes:$core:$lib/bucket.jar:$lib/caffeine-3.2.2.jar:$lib/snakeyaml-2.2.jar"
compiler=(java -m jdk.compiler/com.sun.tools.javac.Main)
maven=https://repo.maven.apache.org/maven2
fetch() {
    local url=$1 path=$2 digest=$3
    if [[ ! -f "$path" ]]; then
        curl -fsSL --retry 3 "$url" -o "$path.part"
        echo "$digest  $path.part" | sha256sum -c - >&2
        mv "$path.part" "$path"
    fi
    echo "$digest  $path" | sha256sum -c - >&2
}
prepare() {
    mkdir -p "$ab" "$lib" "$work/classes"
    fetch https://codeload.github.com/amrith92/admission-bench/tar.gz/5296537f6a41d61f8fe01a21942e348671736c72 \
        "$work/source.tgz" 2dcc3e991e0558bdbaded702bf2f16c8cb2475894039d9e3e61ef7d20a04f026
    tar -xzf "$work/source.tgz" -C "$ab" --strip-components=1
    fetch "$maven/io/github/amrith92/ratebraid-core/1.1.0/ratebraid-core-1.1.0.jar" "$core" \
        8b0b4ad5c3d9a88f630752eb489e78679b0ae4f0e486387392e1fd3a15f65b53
    fetch "$maven/com/bucket4j/bucket4j_jdk17-core/8.14.0/bucket4j_jdk17-core-8.14.0.jar" "$lib/bucket.jar" \
        6cd5536842973be991f27cc5adcbcaf3bf94a8d542a4a7d28aa82ef6e9d7924e
    fetch "$maven/com/github/ben-manes/caffeine/caffeine/3.2.2/caffeine-3.2.2.jar" "$lib/caffeine-3.2.2.jar" \
        c74a6c72221dfb76eb92f2bb40108ea561a7da2f315dc3b1e64afa8f077f210c
    fetch "$maven/org/yaml/snakeyaml/2.2/snakeyaml-2.2.jar" "$lib/snakeyaml-2.2.jar" \
        1467931448a0817696ae2805b7b8b20bfb082652bf9c4efaed528930dc49389b
    (cd "$ab"
     "${compiler[@]}" -cp "$cp" -d "$work/classes" Limiter.java Dense.java Exact.java Replay.java \
         Workload.java Footprint.java Tests.java Worker.java Study.java BucketCache.java Ratebraid.java \
         Conformance.java "$here"/{Pilot,Matched}.java)
    echo 'Premain-Class: bench.Footprint' > "$work/manifest"
    java -m jdk.jartool/sun.tools.jar.Main cfm "$work/agent.jar" "$work/manifest" \
        -C "$work/classes" bench/Footprint.class
}
replay() {
    java -Xmx"${HEAP:-6g}" -javaagent:"$work/agent.jar" \
        --add-opens=java.base/java.util=ALL-UNNAMED \
        --add-opens=java.base/java.lang=ALL-UNNAMED \
        --add-opens=java.base/java.util.concurrent=ALL-UNNAMED \
        --add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED \
        --add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED \
        --add-opens=java.base/java.time=ALL-UNNAMED -cp "$cp" "$@"
}
mode=${1:-help}
if [[ "$mode" == prepare ]]; then prepare; exit; fi
if [[ ! -f "$work/agent.jar" ]]; then echo 'Run bash run.sh prepare first' >&2; exit 1; fi
shift || true
case "$mode" in
    demo) replay bench.Pilot "$here/demo.csv" 2 2 1 1 1 16384 1 ;;
    pilot) replay bench.Pilot "$@" ;;
    reserve)
        cd "$ab"
        bash fetch.sh twitter >&2
        replay bench.Matched 5 reserve
        ;;
    public)
        dest=$(realpath -m "${1:?new result directory required}")
        mkdir "$dest"
        cd "$ab"
        bash fetch.sh twitter >&2
        for name in million churn returning flash hot-route stock cluster006 cluster001 cluster002 cluster003; do
            replay bench.Matched 5 "$name" > "$dest/$name.csv"
        done
        ;;
    conformance)
        cd "$ab"
        names=(exact dense bucket ratebraid-shared)
        java -cp "$cp" bench.Tests "${names[@]}" >&2
        java -cp "$cp" bench.Conformance "${names[@]}" > "$work/histories.csv"
        python3 -c 'import audit,sys; audit.histories(sys.argv[1],sys.argv[2:])' "$work/histories.csv" "${names[@]}" >&2
        cat "$work/histories.csv"
        ;;
    paced)
        dest=$(realpath -m "${1:?new result directory required}")
        mkdir "$dest"
        engines=(exact dense bucket ratebraid-shared)
        for i in 1 2 3 4 5; do
            HEAP=2g replay bench.Replay paced churn,flash,hot-route,returning,stock \
                "$(IFS=,; echo "${engines[*]}")" > "$dest/round-$i.csv"
            engines=("${engines[@]:1}" "${engines[0]}")
        done
        ;;
    *) echo 'Usage: bash run.sh prepare | demo | pilot CSV sRate sBurst tRate tBurst aRate slotBudget rounds [shared|retry|optimized] | conformance | reserve | public DIR | paced DIR' >&2; exit 1 ;;
esac
