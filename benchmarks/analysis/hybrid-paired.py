#!/usr/bin/env python3
"""Paired comparison for hybrid-matrix CSVs, not a load-generation program.

Each seed provides one matched input trace for candidate and control.
Bootstrap intervals resample paired seeds; at n<5 report range only.
Do not interpret either a one-seed smoke or an interval over five synthetic
traces as a population-wide uncertainty estimate. Timing ranks are
suppressed when aggregate or labelled legitimate utility differs by >1pp.
"""
import argparse
import csv
import itertools
import pathlib
import statistics

HYBRIDS = [('hybrid', 8192, 57344), ('hybrid', 8192, 360448)]
CONTROLS = [
    [('exact-fixed', 131072, 4096), ('exact-fifo-fixed', 131072, 4096),
     ('ratebraid', 16384, 4096)],
    [('exact-fixed', 524288, 4096), ('exact-fifo', 0, 4096),
     ('exact-shrink', 0, 4096), ('ratebraid', 65536, 4096), ('bucket4j', 0, 4096)],
]


def config(r):
    return r['engine'], int(r['width']), int(r['hot'])


def index(rows):
    out = {}
    for r in rows:
        k = (config(r), int(r['scale']), int(r['recoverySec']), r['phase'], int(r['seed']))
        if k in out:
            raise ValueError(f'duplicate trace cell: {k}')
        if int(r['unsafe']):
            raise ValueError(f'unsafe grant: {k}')
        out[k] = r
    return out


def ratio(r, n, d):
    # May exceed 100% in a separate ideal replay: path-dependent shared
    # budgets do not preserve the composition of the oracle's admissions.
    return 100 * int(r[n]) / int(r[d]) if int(r[d]) else None


def summarize(values):
    if not values:
        return '—'
    m = statistics.median(values)
    if len(values) < 5:
        return f'{m:+.2f} [{min(values):+.2f}, {max(values):+.2f}] range'
    # The study uses five pairs, so enumerate every n^n paired resample.
    # This is a descriptive percentile interval, not a formal claim of power.
    if len(values) > 6:
        raise ValueError('study expects at most six independent seeds')
    samples = sorted(statistics.median(s) for s in itertools.product(values, repeat=len(values)))
    low, high = samples[int(.025 * (len(samples) - 1))], samples[int(.975 * (len(samples) - 1))]
    return f'{m:+.2f} [{low:+.2f}, {high:+.2f}] boot95'


def compare(t, candidate, control, scale, horizon, phase):
    seeds = sorted({k[4] for k in t if k[:4] == (candidate, scale, horizon, phase)}
                   & {k[4] for k in t if k[:4] == (control, scale, horizon, phase)})
    pairs = [(t[candidate, scale, horizon, phase, s], t[control, scale, horizon, phase, s]) for s in seeds]
    if not pairs:
        return None
    metrics = [('grants', 'idealGrants'), ('goodGrants', 'idealGood'), ('lateGoodGrants', 'idealLateGood')]
    diffs = [[ratio(a, n, d) - ratio(b, n, d) for a, b in pairs
              if ratio(a, n, d) is not None and ratio(b, n, d) is not None] for n, d in metrics]
    # Do not compare latency for significantly unequal utility even if the
    # median delta happens to be small. Both grant and labelled-good match.
    equivalent = all(len(v) == len(pairs) and all(abs(x) <= 1 for x in v) for v in diffs[:2])
    tail = [100 * (int(a['p999ns']) / int(b['p999ns']) - 1)
            for a, b in pairs if int(b['p999ns']) > 0] if equivalent else []
    return len(pairs), *(summarize(v) for v in diffs), summarize(tail)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('results', type=pathlib.Path, help='directory containing timing.csv, footprint.csv')
    args = parser.parse_args()
    with (args.results / 'timing.csv').open() as f:
        t = index(csv.DictReader(f))
    with (args.results / 'footprint.csv').open() as f:
        graph = index(csv.DictReader(f))
    print('# Paired hybrid study (descriptive seed uncertainty)\n')
    print('Delta is hybrid minus control. Positive grant delta is higher utility; negative p99.9 delta is faster. '
          'Latency omitted when either aggregate or labelled-good grant utility differs by more than 1 percentage point in any seed. '
          'Graphs are single instrumentation snapshots at the same phase; dynamic control peaks may be higher. '
          'No process RSS equality is claimed. The supplied generator uses virtual arrival time, not open-loop wall time.\n')
    for scale, horizon in sorted({k[1:3] for k in t}):
        for phase in ('pressure-1', 'pressure-2', 'drain-late'):
            print(f'\n## Scale {scale}, recovery {horizon}s, {phase}\n')
            print('| Hybrid slots | Control | Paired seeds | Grant Δ pp | Good Δ pp | Late-good Δ pp | p99.9 Δ % | Graph MiB (hybrid / control) |')
            print('|---:|---|---:|---:|---:|---:|---:|---:|')
            for hybrid, controls in zip(HYBRIDS, CONTROLS):
                for ctrl in controls:
                    result = compare(t, hybrid, ctrl, scale, horizon, phase)
                    if not result:
                        continue
                    def memory(c):
                        xs = [int(r['reachableBytes']) / 2**20 for k, r in graph.items()
                              if k[:4] == (c, scale, horizon, phase)]
                        return f'{statistics.median(xs):.2f}' if xs else '—'
                    print('|', hybrid[2], '|', f'{ctrl[0]} ({ctrl[1]}, {ctrl[2]})', '|',
                          ' | '.join(map(str, result)), '|', f'{memory(hybrid)} / {memory(ctrl)}', '|')


if __name__ == '__main__':
    main()
