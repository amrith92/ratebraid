#!/usr/bin/env bash
# Run via run.sh after setup. Use a fresh WORK for each series.
set -euo pipefail
out=results/words
layout=WORDS
prior=FIXED
rev=${WORDS_BASE:-1730aa04e3ea0cd23aa8bbcff97e5891b15327eb}
if [[ ${PIPELINE:-0} == 1 ]]; then
    out=results/pipeline
    layout=PIPELINED
    prior=WORDS
    rev=${PIPELINE_BASE:-e5cc2e138e34c39d88a7897abd2a6ff6208eaeb6}
fi
mkdir -p "$out"
cpbase='bench/classes:bench/lib/*'
case ${1:-all} in
prepare)
    mkdir words-base
    git -C engine archive "$rev" core/src/main/java | tar xf - -C words-base
    python3 profile/pair.py words-pair words-base/core/src/main/java/io/ratebraid/core "${rev:0:7}"
    sed -i -e "s/OldOwnedAdmission.Layout.FIXED/OldOwnedAdmission.Layout.$prior/" \
        -e "s/init(\"FIXED\")/init(\"$layout\")/" -e "s/\"candidate\"/\"$layout\"/" \
        -e 's/(tick+pass)/(tick+pass+Integer.getInteger("reverse",0))/' \
        -e 's/Random(92843)/Random(Integer.getInteger("salt",92843))/' words-pair/Twins.java
    sed -e 's/Frontier.seed=4;/Frontier.seed=Integer.getInteger("seed",4);/' \
        -e 's/Random(92843)/Random(Integer.getInteger("salt",92843))/' \
        bench/Affinity.java > words-pair/Affinity.java
    sed "s/Layout.FIXED/Layout.$layout/" bench/Footprint.java > words-pair/Footprint.java
    grep -Fq "init(\"$layout\")" words-pair/Twins.java
    grep -Fq "OldOwnedAdmission.Layout.$prior" words-pair/Twins.java
    grep -q 'Integer.getInteger("seed",4)' words-pair/Affinity.java
    java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d words-pair words-pair/*.java
    if [[ $layout == PIPELINED ]]; then
        bash profile/variants.sh
        python3 profile/centered.py centered
        python3 profile/pipeline_count.py counted
        python3 profile/guarded.py guarded
        python3 profile/pipeline_count.py guardcount guarded/PackedLedger.java
        java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d guarded guarded/PackedLedger.java
        java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d guardcount guardcount/{PackedLedger,Measured}.java
        java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d centered centered/PackedLedger.java
        java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d counted counted/{PackedLedger,Measured}.java
    fi
    ;;
pair|repeat)
    seed=${2:-4}
    if [[ $1 == repeat ]]; then
        out=$out/isolated
        mkdir -p "$out"
    fi
    taskset -c "${PAIR_CPUS:-4-8}" java -ea -Dseed="$seed" -Dsalt=$((92839+seed)) \
        -Dreverse=$((seed%2)) -XX:+UseSerialGC -XX:-UsePerfData -Xms160m -Xmx3900m -Xmn64m \
        -cp "words-pair:$cpbase" Twins >"$out/pair-$seed.csv" 2>"$out/pair-$seed.log"
    ;;
measure)
    opts=(-ea -XX:+UseSerialGC -XX:-UsePerfData -Xms160m -Xmx2800m -Xmn64m -XX:TLABSize=2048 -XX:-ResizeTLAB)
    sed "s/Layout.FIXED/Layout.$prior/" bench/Footprint.java >words-base/Footprint.java
    find words-base/core/src/main/java -name '*.java' >words-base/sources
    java -m jdk.compiler/com.sun.tools.javac.Main -cp "bench/classes:$(printf '%s:' bench/lib/*.jar)" \
        -d oldclasses @words-base/sources words-base/Footprint.java
    taskset -c "${SCALAR_CPUS:-2,3}" java "${opts[@]}" -cp "oldclasses:$cpbase" Footprint >"$out/prior-footprint.csv"
    for i in 1 2 3; do
        taskset -c "${SCALAR_CPUS:-2,3}" java "${opts[@]}" -cp "words-pair:$cpbase" Footprint >"$out/footprint-$i.csv"
    done
    if [[ $layout == PIPELINED ]]; then
        for mode in words combined colocated overlap centered guarded; do
            bash words.sh scalar "$mode"
        done
    else
        bash words.sh scalar scalar
    fi
    ;;
scalar)
    mode=${2:?pass a variant}
    case "$mode" in
        words) layout=WORDS ;;
        combined|scalar) ;;
        overlap|colocated|centered|guarded) test -f "$mode/io/ratebraid/core/OwnedAdmission.class" || test -f "$mode/io/ratebraid/core/PackedLedger.class" ;;
        *) exit 2 ;;
    esac
    taskset -c "${SCALAR_CPUS:-2,3}" java -ea -XX:-UsePerfData -XX:+UseSerialGC \
        -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -Xmx2800m -Xmn64m -cp "$mode:$cpbase" \
        Measured 100000000 105000000 100000000 "$layout" >"$out/$mode.csv" 2>"$out/$mode.log"
    ;;
counts)
    test "$layout" = PIPELINED
    for prefix in "" guard-; do
        classes=counted
        if [[ $prefix == guard- ]]; then classes=guardcount; fi
        taskset -c "${COUNT_CPUS:-0,1}" nice -n 10 java -ea -XX:-UsePerfData -XX:+UseSerialGC \
            -Xms160m -Xmx2800m -Xmn64m -cp "$classes:$cpbase" Measured 100000000 105000000 \
            100000000 PIPELINED "$out/${prefix}counts.csv" >"$out/${prefix}instrumented.csv" 2>"$out/${prefix}instrumented.log"
    done
    ;;
resident)
    mkdir -p warmed
    # The small warm-up stripe cannot represent WORDS. Restore the selected layout before the 100M allocation.
    sed 's/hot=1048576; Lim warm=make();/hot=1048576; System.setProperty("layout","FIXED"); Lim warm=make(); System.setProperty("layout","'"$layout"'");/' \
        bench/Resident.java > warmed/Resident.java
    java -m jdk.compiler/com.sun.tools.javac.Main -cp "bench/classes:$(printf '%s:' bench/lib/*.jar)" -d warmed warmed/Resident.java
    taskset -c "${SCALAR_CPUS:-2,3}" java -ea -Dlayout="$layout" -XX:-UsePerfData -XX:+UseSerialGC \
        -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -Xmx3000m -Xmn64m -cp "warmed:$cpbase" \
        Resident aligned cold 100000000 4 86400 0 0 105000000 >"$out/resident-fill.csv" 2>"$out/resident-fill.log"
    mv "resident-$layout.csv" "$out/resident.csv"
    ;;
ingress)
    taskset -c "${INGRESS_CPUS:-0-8}" java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xmx2800m -Xmn64m \
        -cp "$cpbase" Ingress "$layout" >"$out/ingress.csv" 2>"$out/ingress.log"
    ;;
all)
    bash words.sh prepare
    bash words.sh pair 4
    bash words.sh pair 17
    bash words.sh measure
    if [[ $layout == PIPELINED ]]; then bash words.sh counts; fi
    bash words.sh resident
    bash words.sh ingress
    if [[ $layout == PIPELINED ]]; then python3 profile/check_pipeline.py "$out"; fi
    ;;
*) echo "Unknown words task" >&2; exit 2 ;;
esac
