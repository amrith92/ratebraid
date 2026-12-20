#!/usr/bin/env bash
# Set WORK as for run.sh. Run after compiling the benchmark sources.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../../.." && pwd)
jar=$(realpath "${TLA_JAR:?TLC 2.19 jar required}")
work=$(cd "${WORK:?compiled experiment directory}" && pwd)
cd "$repo/formal/tla"
meta=$(mktemp -d)
trap 'rm -rf "$meta"' EXIT
java -Xmx300m -jar "$jar" -workers 1 -metadir "$meta" -dump dot,actionlabels "$work/graph.dot" \
    -config Deadlinegood.cfg Deadline.tla >"$work/checks/graph.log" 2>&1
cd "$work"
python3 -B "$here/edges.py" graph.dot checks/graph.log >edges
java -ea -cp 'bin:lib/*' Refinement edges >checks/refinement.log
one=${ONE_CPU:-4}
two=${TWO_CPUS:-4,5}
echo 'cpus,yield,sent,received,receivedAt20s,elapsedNs,maxGapNs,censored' >raw/progress.csv
for set in "$one" "$two";do
    for cooperate in false true;do
        taskset -c "$set" java -cp bin ProgressTrial "$cooperate" >>raw/progress.csv
    done
done
mkdir -p jc/tests
cd jc
for artifact in org/openjdk/jcstress/jcstress-core/0.16/jcstress-core-0.16.jar \
        net/sf/jopt-simple/jopt-simple/4.6/jopt-simple-4.6.jar \
        net/java/dev/jna/jna/5.8.0/jna-5.8.0.jar net/java/dev/jna/jna-platform/5.8.0/jna-platform-5.8.0.jar;do
    test -f "${artifact##*/}" || curl -fsSL --retry 2 "https://repo.maven.apache.org/maven2/$artifact" -o "${artifact##*/}"
done
sha256sum -c "$here/stress/jars.sha256"
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$(printf '%s:' *.jar)$work/bin" \
    -processor org.openjdk.jcstress.infra.processors.JCStressTestProcessor -d tests "$here/stress/MailboxPublication.java"
taskset -c "$two" java -cp "tests:*:$work/bin" org.openjdk.jcstress.Main -t 'io.ratebraid.stress.MailboxPublication' \
    -c 2 -af NONE -m quick -iters 4 -time 200 -f 1 -hs 128 -v >../checks/jcstress.log 2>&1
