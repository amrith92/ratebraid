"""Check measurements and print paired descriptive summaries. Uses the Python standard library."""
from pathlib import Path
import csv
import sys
from statistics import median

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[1] / 'analysis/indexed-expiry'


def rows(name):
    with (root / (name + '.csv')).open() as f:
        return [{k: int(v) if v.lstrip('-').isdigit() else v for k, v in row.items()}
                for row in csv.DictReader(f)]


def ratio(r):
    return 100 * r['oracleHits'] / r['oracle']


def compare(rs, candidate, control):
    base = {(r['seed'], r['phase']): r for r in rs if r['engine'] == control}
    pairs = [(r, base[r['seed'], r['phase']]) for r in rs if r['engine'] == candidate]
    assert len(pairs) == len(base) == 7
    assert all(a['oracle'] == b['oracle'] and a['offers'] == b['offers'] for a, b in pairs)
    return [sum(a[k] < b[k] for a, b in pairs) for k in ('p99ns', 'p999ns')]


def analyze():
    sampled = 0
    for shape in ['frontier', 'frontier-heavy', 'sustained', 'churn']:
        data = rows(shape)
        engines = ['renewal', 'direct'] if shape == 'churn' else [
            'blocks', 'renewal', 'split', 'indexed', 'bypass', 'direct']
        phases = 12 if shape == 'churn' else 3
        assert len(data) == len(engines) * 8 * phases
        assert all(r['shape'] == shape and not r['unsafe'] and r['oracleHits'] <= r['oracle'] for r in data)
        sampled += sum(r['offers'] for r in data)
        graph = {r['engine']: r['reachableBytes'] for r in data if r['mode'] == 'graph'}
        assert graph['direct'] <= graph['renewal']
        print(shape, 'recovery %, p99 / p99.9 / grant p99.9 ns, false denials, bytes')
        t = [r for r in data if r['mode'] == 'time']
        for engine in engines:
            for phase in range(phases):
                group = [r for r in t if r['engine'] == engine and r['phase'] == phase]
                assert sorted(r['seed'] for r in group) == list(range(731, 738))
            if shape == 'churn':
                all_runs = [r for r in t if r['engine'] == engine]
                print(engine, 'worst', round(min(map(ratio, all_runs)), 4), 'weighted',
                      round(100 * sum(r['oracleHits'] for r in all_runs) / sum(r['oracle'] for r in all_runs), 4),
                      'phases', [round(median(ratio(r) for r in all_runs if r['phase'] == i), 3)
                                 for i in range(phases)])
                continue
            group = [r for r in t if r['engine'] == engine and r['phase'] == 2]
            print(engine, round(median(map(ratio, group)), 4),
                  *[median(r[k] for r in group) for k in ('p99ns', 'p999ns', 'grantP999ns', 'legalDenials')],
                  graph[engine])
        if shape != 'churn':
            for a, b in [('direct','renewal'), ('direct','blocks'), ('indexed','split'), ('bypass','indexed')]:
                print(a, 'vs', b, 'lower p99 / p99.9', compare([r for r in t if r['phase'] == 2], a, b))
    print('oracle offers', sampled)
    first, repeated = rows('Boundary'), rows('Renew')
    assert len(first) == 20 and len(repeated) == 220
    assert all(r['early'] == r['duplicates'] == 0 for r in first)
    assert all(r['early'] == r['duplicate'] == 0 for r in repeated)
    for n in [120000, 150000]:
        for engine in ['renewal','direct']:
            g = [r for r in first if r['layout'] == engine and r['offers'] == n]
            h = [r for r in repeated if r['layout'] == engine and r['offers'] == n and r['period']]
            assert len(g) == 5 and len(h) == 50
            print(engine, n, 'bytes', g[0]['bytes'], 'median due %', median(100*r['due']/r['initial'] for r in g),
                  'worst renewal %', min(100*r['renewed']/r['previous'] for r in h),
                  'worst all offers %', min(100*r['grants']/n for r in h))
        assert max(r['bytes'] for r in first if r['layout'] == 'direct') <= min(
            r['bytes'] for r in first if r['layout'] == 'renewal')
    print('early / duplicate probes', sum(r['initial'] for r in first) + sum(r['previous'] for r in repeated),
          sum(r['due'] for r in first) + sum(r['grants'] for r in repeated))
    offgrid = rows('OffGrid')
    assert len(offgrid) == 10 and all(r['early'] == r['duplicates'] == 0 for r in offgrid)
    for label in ['renewal', 'direct']:
        values = [r for r in offgrid if r['profile'] == label]
        print('minute', label, 'median %', median(100*r['due']/r['initial'] for r in values))
    print('deadline checks', sum(r['checks'] for r in rows('CompactAudit')))


if __name__ == '__main__':
    analyze()
