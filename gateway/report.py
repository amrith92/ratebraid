"""Validate matched HTTP traces and summarize completed work. No third-party dependencies."""
from collections import defaultdict
import csv
from math import ceil
from pathlib import Path
from statistics import median
import sys


def read(path):
    with path.open(newline='') as stream:
        return list(csv.DictReader(stream))


def p99(rows, field):
    if not rows:
        return float('nan')
    return sorted(int(r[field]) for r in rows)[ceil(.99 * len(rows)) - 1] / 1e6


def report(folder):
    engines = ['atomic', 'bucket4j', 'locked', 'reference', 'resilience4j']
    names = engines + [e + '-split' for e in engines] + ['reference-reclaim']
    metrics = defaultdict(dict)
    scheduled = {}
    for entry in read(folder / 'server.csv'):
        block = int(entry['block'])
        name = entry['engine']
        rows = read(folder / f'{block}-{name}.csv')
        if (len(rows) != 2200 or int(entry['attempts']) != len(rows)
                or int(entry['upstream']) != sum(r['status'] == '204' for r in rows)
                or any(r['status'] not in ('204', '429') for r in rows)):
            raise ValueError(('inconsistent client and upstream', entry))
        if block == -1:
            continue
        trace = [(r['group'], r['peer'], r['sequence'], r['dueNs']) for r in rows]
        if scheduled.setdefault(block, trace) != trace or block in metrics[name]:
            raise ValueError(('different trace or duplicate block', entry))
        # Warm the owner for one second. Account for every scheduled request in the next four.
        measured = [r for r in rows if int(r['dueNs']) >= 1_000_000_000]
        good = [r for r in measured if r['group'] == '1']
        if len(good) != 160 or len(measured) != 1760:
            raise ValueError('incomplete measured interval')
        done = [r for r in good if r['status'] == '204']
        # Include idle peers and a zero-throughput convention for starvation.
        counts = [sum(int(r['peer']) == i for r in done) for i in range(8)]
        fairness = sum(counts)**2 / (8 * sum(x*x for x in counts)) if done else 0.
        metrics[name][block] = (len(done) / 4, sum(r['status'] == '204' for r in measured) / 4,
                                fairness, min(counts), p99(done, 'elapsedNs'), p99(good, 'elapsedNs'),
                                p99(measured, 'lateNs'), int(entry['admissionBytes']) / len(rows))
    if set(names) != set(metrics) or any(set(m) != set(range(5)) for m in metrics.values()):
        raise ValueError('expected five blocks of each engine')
    print('engine,goodPerSec,totalPerSec,jain,minGoodCount,good204P99ms,goodAllP99ms,sendLateP99ms,bytesPerCheck')
    for name in names:
        columns = zip(*metrics[name].values())
        print(name, *(f'{median(c):.3f}' for c in columns), sep=',')


if __name__ == '__main__':
    report(Path(sys.argv[1]))
