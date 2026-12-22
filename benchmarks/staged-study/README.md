# Reproducing the staged admission experiments

Start from the [paced harness setup](../block-study/) with JDK 21,
Python 3.10+, Linux, a built JMH JAR and the footprint agent. The
companion [report](../analysis/staged-admission/) distinguishes normal
timing, root diagnostics, simulated worker stalls and boundary recovery.

```sh
mkdir -p study/probes
javac -cp "$JAR" -d study/probes benchmarks/staged-study/*.java
CP="study/probes:$JAR"
java -cp "$CP" io.ratebraid.core.CompactAudit > study/audit.csv
java -cp "$CP" io.ratebraid.benchmarks.Renew 5 > study/renew.csv
opens=$(python3 -c 'import runpy; print(" ".join("--add-opens=java.base/"+m+"=ALL-UNNAMED" for m in runpy.run_path("benchmarks/shared-pool-matrix.py")["MODULES"]))')
java -javaagent:"$AGENT" $opens -cp "$CP" io.ratebraid.benchmarks.Boundary 5 > study/boundary.csv
python3 benchmarks/shared-pool-matrix.py "$JAR" "$AGENT" study/first-recovery \
  --engines grouped,blocks,staged --shapes frontier,frontier-heavy,sustained --seeds 701,702,703,704,705
python3 benchmarks/shared-pool-matrix.py "$JAR" "$AGENT" study/repeat-recovery \
  --engines blocks,staged,renewal --shapes frontier,frontier-heavy,sustained --seeds 711,712,713,714,715
for mode in normal,stall quota rival; do
  python3 benchmarks/block-study/run.py "$JAR" "study/first-$mode" --staged \
    --modes "$mode" --seeds 701,702,703,704,705
done
for mode in normal,stall quota; do
  python3 benchmarks/block-study/run.py "$JAR" "study/repeat-$mode" --renewal \
    --modes "$mode" --seeds 711,712,713,714,715
done
python3 benchmarks/staged-study/report.py
```

The last command checks the committed tables. Each hosted mode group
ran on a separate shared VM. A quota run uses a temporary systemd
service under the caller's account and needs noninteractive sudo.
No other mode needs sudo. Keep each comparison on one machine.
The storage revision compiled the changed core classes and replay
ahead of the [same pinned JMH dependencies](../analysis/block-expiry/).
The rerun added the renewal profile to the benchmark drivers. All
limiter bytecode was built from ccd2e78ad0c97993020248e0f5aa511577533f31.

Both study switches select full training and background compilation.
A plain fork contains no injected probes. The diagnostic JVM uses
a disposable copy with root timestamps. In this mode acquisition
measures time up to the final successful root acquisition, including
retries on the old path. Hold time covers the last acquisition until
immediately before releasing the root. Root times exclude earlier
aborted lock holds. Peer fields refer to worker one. The stall
treatment arms worker zero every 800 calls and parks it for at least
1 ms on the first subsequent granted keyed write. The pause runs
inside the root lock on the conventional path and outside it on
the staged path. Stalls never run in ordinary timing forks.

Every fork has 192,000 measured calls after two fresh 320,000-offer
training passes and a further 128,000 warm-up calls. A row for window
-1 covers the complete measurement. Each other row covers one of six
320 ms windows. Timely counts include only successful calls completing
within the specified interval from scheduled arrival. Divide by 1.92 s
to obtain timely grants per scheduled second. Each JVM drains all work.
The injected policy clock advances 100 µs per offer versus 10 µs of
scheduled wall time. These are synthetic in-process tests. No network,
external queue, Kubernetes pod or user handler was measured.
