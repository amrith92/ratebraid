#!/usr/bin/env bash
set -euo pipefail
dist=$(realpath "${1:?Instructive distribution directory required}")
output=${2:?Use a new output directory}
classes=${3:-bench/classes}
n=${LIVE:-100000000}
slots=${SLOTS:-105000000}
agent=$dist/lib/agent.jar
cli=$dist/bin/instructive
test -x "$cli" && test -f "$agent" || exit 2
mkdir "$output"
out=$(realpath "$output")
sha256sum "$agent" "$dist"/lib/{analyse,disassemble,recording}.jar > "$out/jars.sha256"
python3 - "$out" <<'PY'
from pathlib import Path
import sys
s=Path('bench/Measured.java').read_text()
for marker in ('public final class Measured {','        long startCpu=', '        Arrays.sort(lat);'):
    assert s.count(marker)==1,marker
s=s.replace('public final class Measured {','''import instructive.agent.Sampler;
import instructive.agent.Recorder;
public final class Instructions {''')
s=s.replace('        long startCpu=', '''        if (!Sampler.methodTrackingAvailable() || !Sampler.codeCacheAvailable())
            throw new IllegalStateException("Missing compiled-method data");
        Sampler.resetCounts();
        long initialTicks=Sampler.cpuTicks();
        try (var rec=Recorder.create(java.nio.file.Path.of(args[4]))) {
        if (!Sampler.start()) throw new IllegalStateException("Sampling failed");
        long startCpu=''')
s=s.replace('        Arrays.sort(lat);','''        if (!Sampler.stop() || Sampler.cpuTicks() <= initialTicks)
            throw new IllegalStateException("Missing CPU samples");
        System.err.println("ticks "+(Sampler.cpuTicks()-initialTicks));
        rec.capture();
        }
        Arrays.sort(lat);''')
(Path(sys.argv[1])/'Instructions.java').write_text(s)
PY
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$classes:$agent" -d "$out" "$out/Instructions.java"
taskset -c "${INSTRUCTION_CPUS:-2,3}" java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xmx2800m -Xmn64m \
  --enable-native-access=ALL-UNNAMED -javaagent:"$agent" -cp "$out:$classes:$agent:bench/lib/*" \
  Instructions "$n" "$slots" "$n" "${INSTRUCTION_LAYOUT:-FIXED}" "$out/churn.rec" > "$out/run.csv" 2> "$out/run.log"
"$cli" hotspots "$out/churn.rec" --top 12 > "$out/hotspots.txt"
for rank in 1 2 3;do
  "$cli" profile "$out/churn.rec" "$rank" --bytes --all > "$out/rank-$rank.txt"
  python3 engine/benchmarks/analysis/validate_instructive_listing.py "$out/rank-$rank.txt"
done
python3 profile/summary.py "$out"
