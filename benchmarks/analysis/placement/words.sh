#!/usr/bin/env bash
# Run via run.sh after setup. Use a fresh WORK for each series.
set -euo pipefail
out=results/words
mkdir -p "$out"
cpbase='bench/classes:bench/lib/*'
case ${1:-all} in
prepare)
    mkdir words-base
    rev=${WORDS_BASE:-1730aa04e3ea0cd23aa8bbcff97e5891b15327eb}
    git -C engine archive "$rev" core/src/main/java | tar xf - -C words-base
    python3 profile/pair.py words-pair words-base/core/src/main/java/io/ratebraid/core "${rev:0:7}"
    sed -i -e 's/init("FIXED")/init("WORDS")/' -e 's/"candidate"/"WORDS"/' \
        -e 's/(tick+pass)/(tick+pass+Integer.getInteger("reverse",0))/' \
        -e 's/Random(92843)/Random(Integer.getInteger("salt",92843))/' words-pair/Twins.java
    sed -e 's/Frontier.seed=4;/Frontier.seed=Integer.getInteger("seed",4);/' \
        -e 's/Random(92843)/Random(Integer.getInteger("salt",92843))/' \
        bench/Affinity.java > words-pair/Affinity.java
    sed 's/Layout.FIXED/Layout.WORDS/' bench/Footprint.java > words-pair/Footprint.java
    grep -q 'init("WORDS")' words-pair/Twins.java
    grep -q 'Integer.getInteger("seed",4)' words-pair/Affinity.java
    java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d words-pair words-pair/*.java
    ;;
pair)
    seed=${2:-4}
    taskset -c "${PAIR_CPUS:-4-8}" java -ea -Dseed="$seed" -Dsalt=$((92839+seed)) \
        -Dreverse=$((seed%2)) -XX:+UseSerialGC -XX:-UsePerfData -Xms160m -Xmx3900m -Xmn64m \
        -cp "words-pair:$cpbase" Twins >"$out/pair-$seed.csv" 2>"$out/pair-$seed.log"
    ;;
measure)
    opts=(-ea -XX:+UseSerialGC -XX:-UsePerfData -Xms160m -Xmx2800m -Xmn64m -XX:TLABSize=2048 -XX:-ResizeTLAB)
    find words-base/core/src/main/java -name '*.java' >words-base/sources
    java -m jdk.compiler/com.sun.tools.javac.Main -cp "bench/classes:$(printf '%s:' bench/lib/*.jar)" \
        -d oldclasses @words-base/sources bench/Footprint.java
    taskset -c "${SCALAR_CPUS:-2,3}" java "${opts[@]}" -cp "oldclasses:$cpbase" Footprint >"$out/prior-footprint.csv"
    for i in 1 2 3; do
        taskset -c "${SCALAR_CPUS:-2,3}" java "${opts[@]}" -cp "words-pair:$cpbase" Footprint >"$out/footprint-$i.csv"
    done
    taskset -c "${SCALAR_CPUS:-2,3}" java "${opts[@]}" -cp "$cpbase" \
        Measured 100000000 105000000 100000000 WORDS >"$out/scalar.csv" 2>"$out/scalar.log"
    ;;
resident)
    mkdir warmed
    # The small warm-up stripe cannot represent WORDS. Restore WORDS before the 100M allocation.
    sed 's/hot=1048576; Lim warm=make();/hot=1048576; System.setProperty("layout","FIXED"); Lim warm=make(); System.setProperty("layout","WORDS");/' \
        bench/Resident.java > warmed/Resident.java
    java -m jdk.compiler/com.sun.tools.javac.Main -cp "bench/classes:$(printf '%s:' bench/lib/*.jar)" -d warmed warmed/Resident.java
    taskset -c "${SCALAR_CPUS:-2,3}" java -ea -Dlayout=WORDS -XX:-UsePerfData -XX:+UseSerialGC \
        -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -Xmx3000m -Xmn64m -cp "warmed:$cpbase" \
        Resident aligned cold 100000000 4 86400 0 0 105000000 >"$out/resident-fill.csv" 2>"$out/resident-fill.log"
    mv resident-WORDS.csv "$out/resident.csv"
    ;;
ingress)
    taskset -c "${INGRESS_CPUS:-0-8}" java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xmx2800m -Xmn64m \
        -cp "$cpbase" Ingress WORDS >"$out/ingress.csv" 2>"$out/ingress.log"
    ;;
all)
    bash words.sh prepare
    bash words.sh pair 4
    bash words.sh pair 17
    bash words.sh measure
    bash words.sh resident
    bash words.sh ingress
    ;;
*) echo "Unknown words task" >&2; exit 2 ;;
esac
