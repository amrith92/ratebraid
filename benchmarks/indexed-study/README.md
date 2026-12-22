# Reproduce the indexed expiry comparison

Use a built JMH JAR containing the candidate and the footprint agent
from the [shared pool setup](../SHARED-POOL.md). Run on Linux with
JDK 21 and Python 3.10+. Set JAR and AGENT to absolute paths.

```sh
mkdir -p study/probes study/results
javac -cp "$JAR" -d study/probes benchmarks/staged-study/*.java benchmarks/indexed-study/OffGrid.java
for shape in boundary frontier frontier-heavy sustained churn; do
  python3 benchmarks/indexed-study/measure.py "study/probes:$JAR" "$AGENT" "$shape" "study/$shape"
  if [ "$shape" = boundary ]; then
    cp study/boundary/*.csv study/results/
  else
    cp "study/$shape/measure.csv" "study/results/$shape.csv"
  fi
done
python3 benchmarks/indexed-study/report.py study/results
```

Each timing fork warms on its own full trace and then measures a new
limiter. The generator shuffles treatments within seven paired key sets.
Hash salts remain fresh. Each graph fork uses instrumentation separately
from timing. Never combine latency observations across hosts. The oracle
tracks actual grants independently of its own ideal decisions. Recovery
counts requests granted by both divided by ideal grants. Legal denials
count rejected requests that could have passed given actual debits.
These quantities can differ after earlier denials.

The single-route boundary probes use independent key sets, wrap the signed
clock, and test one nanosecond early, exactly due, and immediately after
success. The repeated probe revisits previously denied offers too. The
minute control uses the library's allocated fixed-point rate. Timing
includes both granted and rejected calls, excludes explicit maintenance,
and measures in-process single-caller admission without a network or queue.
