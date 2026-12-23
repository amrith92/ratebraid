#!/usr/bin/env bash
# Run from the Ratebraid root on JDK 21 with a full checkout.
set -euo pipefail
kit=$(cd "$(dirname "$0")" && pwd)
out="$kit/out"
ref=${PRESSURE_BASELINE:-794bebfb9f0e222e23135e95002c2812e2b57793}
ab=5296537f6a41d61f8fe01a21942e348671736c72
mkdir -p "$out"/{ab,classes,baseline,tuned}
git archive "$ref" core/src/main/java | tar -x -C "$out/baseline" --strip-components=3
for arm in baseline tuned; do
    src="$out/$arm/src"
    mkdir -p "$src"
    if [[ $arm == baseline ]]; then
        cp -R "$out/baseline/java/." "$src/"
    else
        cp -R core/src/main/java/. "$src/"
    fi
done
fetch() {
    if [[ ! -f "$2" ]]; then
        curl -fsSL --retry 3 "$1" -o "$2.part"
        mv "$2.part" "$2"
    fi
}
cd "$out/ab"
fetch "https://codeload.github.com/amrith92/admission-bench/tar.gz/$ab" ../ab.tgz
echo '2dcc3e991e0558bdbaded702bf2f16c8cb2475894039d9e3e61ef7d20a04f026  ../ab.tgz' | sha256sum -c -
tar -xzf ../ab.tgz --strip-components=1
bash fetch.sh twitter
m=https://repo.maven.apache.org/maven2
fetch "$m/com/bucket4j/bucket4j_jdk17-core/8.14.0/bucket4j_jdk17-core-8.14.0.jar" out/lib/bucket.jar
fetch "$m/com/github/ben-manes/caffeine/caffeine/3.2.2/caffeine-3.2.2.jar" out/lib/caffeine-3.2.2.jar
fetch "$m/org/yaml/snakeyaml/2.2/snakeyaml-2.2.jar" out/lib/snakeyaml-2.2.jar
sha256sum -c dependencies.sha256
lib="$PWD/out/lib"
cp="$out/classes:$lib/bucket.jar:$lib/caffeine-3.2.2.jar:$lib/snakeyaml-2.2.jar"
compiler=(java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main)
for arm in baseline tuned; do
    dir="$out/$arm"
    mkdir -p "$dir/classes"
    find "$dir/src" -name '*.java' > "$dir/sources"
    "${compiler[@]}" -cp "$cp" -d "$dir/classes" @"$dir/sources"
done
sed '/case "ratebraid-shared" ->/a\            case "ratebraid-combined" -> builder.withSharedRetryAwareTagIndex(16384);' Ratebraid.java > "$out/Ratebraid.java"
"${compiler[@]}" -cp "$cp:$out/tuned/classes" -d "$out/classes" Limiter.java Dense.java Exact.java \
    Replay.java Workload.java Footprint.java Tests.java Worker.java Study.java BucketCache.java \
    "$out/Ratebraid.java" Conformance.java "$kit"/{Matched,Pressure,Report}.java
echo 'Premain-Class: bench.Footprint' > "$out/manifest"
java -m jdk.jartool/sun.tools.jar.Main cfm "$out/agent.jar" "$out/manifest" -C "$out/classes" bench/Footprint.class
