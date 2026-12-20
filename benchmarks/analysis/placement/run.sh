#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../.." && pwd)
work=${WORK:-/tmp/ratebraid-placement-$UID}
mkdir -p "$work"
cd "$work"
case ${1:-help} in
setup)
    test ! -e engine || { echo "Use a fresh WORK directory" >&2; exit 1; }
    mkdir -p evidence results old
    cp -r "$here"/{bench,small,profile,setup,*.sh} .
    ln -s "$repo" engine
    base=${BASE_REV:-6d05b06f14734e57ba957df0b76b852c99853bca}
    git -C "$repo" archive "$base" core/src/main/java | tar xf - -C old
    (cd bench; bash fetch.sh)
    bash compile.sh
    find old/core/src/main/java -name '*.java' >prior.sources
    java -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -proc:none -cp "$(printf '%s:' bench/lib/*.jar)" -d bench/prior @prior.sources
    (cd bench;java -m jdk.compiler/com.sun.tools.javac.Main -cp "prior:$(printf '%s:' lib/*.jar)" -d tools Affinity.java Frontier.java Cycle.java RouteTrace.java)
    ln -s old previous
    cp -r bench/prior bench/base
    cp -r bench/tools/. bench/base/
    ln -s classes bench/slide
    ln -s ../engine small/engine
    (cd small; bash build.sh)
    ;;
route) bash route.sh ;;
block) bash block.sh ;;
three) bash three.sh ;;
staged) bash staged.sh ;;
words) shift; bash words.sh "$@" ;;
pipeline) shift; PIPELINE=1 bash words.sh "$@" ;;
instructions)
    bash profile/instructions.sh "${INSTRUCTIVE_DIST:?set absolute path to an Instructive distribution}"         "${INSTRUCTION_OUT:-profile/instructions}" "${INSTRUCTION_CLASSES:-bench/classes}" ;;
early|retain) bash profile/early.sh "$1" ;;
probe|access|jfr|perf|pair|replicate|repeat-pairs) bash profile/run.sh "$1" ;;
test) bash test.sh; bash full.sh ;;
formal)
    (cd engine/formal/lean; lake build --wfail; bash "$here/axioms.sh") >evidence/lean.log 2>&1
    python3 engine/formal/check-packed-bits.py >evidence/z3.log 2>&1
    bash engine/formal/check-tlc.sh "${TLA_JAR:?set absolute path to tla2tools.jar}" evidence/all-tlc >evidence/all-tlc.log 2>&1 ;;
small)
    cd small
    mkdir -p jmh-lib
    for item in org/openjdk/jmh/jmh-core/1.37/jmh-core-1.37.jar org/openjdk/jmh/jmh-generator-annprocess/1.37/jmh-generator-annprocess-1.37.jar net/sf/jopt-simple/jopt-simple/5.0.4/jopt-simple-5.0.4.jar org/apache/commons/commons-math3/3.6.1/commons-math3-3.6.1.jar;do
        curl -fsSL --retry 3 "https://repo.maven.apache.org/maven2/$item" -o "jmh-lib/${item##*/}"
    done
    sha256sum -c jmh.sha256
    bash small-suite.sh ;;
compare|cold|ready|rolling|ablate|repeat|ingress|scalar|resident|footprint|paired) cd bench; bash "$1.sh" ;;
*) echo "Run setup first. Then test, formal, route, block, three, staged, words, pipeline, probe, access, jfr, perf, pair, replicate, repeat-pairs, instructions, early, retain, compare, scalar, ready, ablate, rolling, repeat, ingress, resident, footprint, paired, cold, small. Results in $work" ;;
esac
