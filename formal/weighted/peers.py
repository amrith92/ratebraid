"""python3 peers.py peers-0.log peers-2.log. One delay per input file."""
import csv
import re
import sys
from collections import defaultdict
from pathlib import Path
from statistics import median

PROFILES = "balanced skew reverse burst overload split".split()
MODES = "postgres fixed fixedQuiet k1 k2 k3".split()


def summarize(src):
    data = {}
    samples = defaultdict(list)
    delays = set()
    for line in src.read_text().splitlines():
        match = re.search(r"PEER_CSV,([-\w]+(?:,[-\w]+){15})", line)
        if not match:
            continue
        delay, trial, profile, mode, *numbers = match.group(1).split(",")
        delays.add(delay)
        assert delay in ("0", "2") and trial in "12345" and profile in PROFILES and mode in MODES
        key = profile, mode, int(trial)
        assert key not in data
        data[key] = list(map(int, numbers))
    assert len(data) == 180 and len(delays) == 1, (len(data), delays)
    delay = delays.pop()
    with src.with_suffix(".csv").open("w") as f:
        writer = csv.writer(f)
        writer.writerow(("delay_ms profile mode trial completed tokens work paise coordinated calls peak "
                         "funded suppressed reserve_p99_ns success_p99_ns all_p99_ns").split())
        for key in sorted(data):
            p, m, t = key
            n, x, y, z, coord, calls, peak, funded, skips, r, s, end = data[key]
            cap = 200 if p == "overload" else 400
            assert 0 <= n < cap and x + 8*y == 56*n
            assert x <= 32*cap and y <= 3*cap and z <= 7*cap
            assert 0 <= coord <= 400 and coord <= calls <= peak*coord
            assert peak <= (int(m[1:]) if m.startswith("k") else 1)
            assert funded <= calls and 0 <= skips <= 400-n
            assert r > 0 and end > 0 and ((n == 0 and s == -1) or (n > 0 and s > 0))
            writer.writerow([delay, *key, *data[key]])
            for group in (p, "all", "ordinary" if p not in ("overload", "split") else "stress"):
                samples[group, m].append((n, cap, x, y, z, coord, calls, peak, funded, skips, r, s, end))
    lines = [f"# Four homes with {delay} ms added per peer RPC", "",
             "Ordinary combines balanced, skew, reversal and burst. Each profile has 2,000 offers per mode. "
             "All combines the six profiles. Percent usage divides total consumption by total issuance. "
             "Times are medians of trial p99s in ms. Success excludes trials without grants. "
             "PostgreSQL counts one pooled contact per reservation. Calls exclude settlement.", "",
             "| Profile | Mode | Completed | Token % | Work % | Bill % | Coord % | Calls/100 | Peak | Funded | Skips | Reserve | Success | All p99 |",
             "|---|---|" + "---:|"*13]
    for p in ["all", "ordinary", *PROFILES]:
        for m in MODES:
            rows = samples[p, m]
            cols = list(zip(*rows))
            capacity = sum(cols[1])
            values = [sum(cols[0])] + [100*sum(cols[i])/(capacity*w) for i, w in ((2,32),(3,3),(4,7))]
            values += [sum(cols[i])/(4*len(rows)) for i in (5,6)]
            values += [max(cols[7]), sum(cols[8]), sum(cols[9])]
            for i in (10,11,12):
                times = [x/1e6 for x in cols[i] if x > 0]
                values.append(median(times) if times else "—")
            lines.append(f"| {p} | {m} | " + " | ".join(f"{x:.2f}" if isinstance(x, float) else str(x)
                                                        for x in values) + " |")
    lines += ["", "## Trial variability", "",
              "| Profile | Mode | Completions | Coordinated attempts | Reserve p99 range | All p99 range |",
              "|---|---|---|---|---|---|"]
    for p in PROFILES:
        for m in MODES:
            rows = samples[p, m]
            ranges = ["%.2f–%.2f" % (min(x[i] for x in rows)/1e6, max(x[i] for x in rows)/1e6)
                      for i in (10,12)]
            lines.append(f"| {p} | {m} | {[x[0] for x in rows]} | {[x[5] for x in rows]} | "
                         + " | ".join(ranges) + " |")
    src.with_suffix(".md").write_text("\n".join(lines) + "\n")


for path in sys.argv[1:]:
    summarize(Path(path))
