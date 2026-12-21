"""Summarize matched offer traces. Each JVM contributes one quantile per phase."""
import csv
from statistics import median
import sys

with open(sys.argv[1], newline="") as f:
    rows = list(csv.DictReader(f))
arms = list(dict.fromkeys(r['arm'] for r in rows))
seeds = sorted({r['seed'] for r in rows})
assert len(seeds) == 8
phases = list(dict.fromkeys(r['phase'] for r in rows))
assert len(phases) == 9 and len(rows) == len(arms) * len(seeds) * len(phases)
index = {(r['arm'], r['phase'], r['seed']): r for r in rows}
assert all(0 <= int(r['live']) <= int(r['mapped']) for r in rows)
fields = 'allowed g99 p99 p999 g999 d99 over10 over100 maintenance'.split()
out = csv.writer(sys.stdout, lineterminator='\n')
out.writerow(['phase', 'arm', *fields, 'protectedLostSum', 'g99Wins', 'p99Wins',
              'allowedDeltaMin', 'allowedDeltaMax', 'g99DeltaMedian', 'g99DeltaMin', 'g99DeltaMax'])
for phase in phases:
    def values(arm, field):
        return [int(index[arm, phase, s][field]) for s in seeds]

    for arm in arms:
        def delta(field):
            return [x - y for x, y in zip(values(arm, field), values('before', field))]

        def wins(field):
            return sum(x < 0 for x in delta(field))

        out.writerow([phase, arm, *(median(values(arm,k)) for k in fields),
                      sum(values(arm,'protectedOracle')) - sum(values(arm,'protected')),
                      wins('g99'), wins('p99'), min(delta('allowed')), max(delta('allowed')),
                      median(delta('g99')), min(delta('g99')), max(delta('g99'))])
