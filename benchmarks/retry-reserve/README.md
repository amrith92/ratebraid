# Retry-aware exact reserve

[Results](ratebraid-retry-results.md) · [Protocol](PROTOCOL.md) · [Grouped observations](summary.csv) · [Configuration](../../docs/COMPACTING_TAG_INDEX.md)

The measurements in raw/ compare the research build with [the compacting backend](https://github.com/amrith92/ratebraid/commit/da90fe1fc8e51a3189b1f220dbf8af086ba6390c). The integrated version moves optional fields to dedicated subclasses so that ordinary compacting stripes keep their previous footprint. The [paired integration reruns](integration/) at 1M use placement seed 17 with every 64th winner or every winner probed. Both reproduced 457 recoveries from 466 initial misses in 9,981,536 reachable bytes. The 10M and 100M observations predate this layout change.

Run from this directory using Python 3.11+ with assertions enabled.

    python3 audit.py
    python3 summary.py | cmp - summary.csv
    python3 report.py | cmp - ratebraid-retry-results.md

For fresh runs use Bash, Git with the baseline commit available, patch, Python 3.11+ and JDK 21. Run `bash run.sh` for a 1M pair or `bash run.sh full` for the whole study. The full run launches two JVMs with heaps up to 2,350 MiB each. An absolute core runtime classpath may be exported as CP in place of Gradle resolution. New results use a fresh directory. Fresh salts outside the controlled placements, CPU availability and JVM object layouts can affect observations and acceptance checks.

The legacy delta reconstructs the earlier 1M diagnostic owner variant in a scratch directory. The benchmark controls tag and exact placement seeds. Production always uses random salts. Retry probes are additional calls. A denial on a scored original offer is a false denial, since every original is entitled to a permit at the scheduled time. The three mid-period sweeps in the off-grid study count unpaid and already-paid identities separately.
