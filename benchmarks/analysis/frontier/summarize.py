"""Validate the matrix, tabulate the measured non-dominated set and aggregate by ready set."""
import csv
import math
import sys
from collections import defaultdict
from pathlib import Path

root = Path(sys.argv[1])
out = root / 'results'
out.mkdir(exist_ok=True)
assert __debug__, 'assertions required'


def save(name, header, rows):
    with (out / name).open('w') as f:
        w = csv.writer(f, lineterminator='\n')
        w.writerow(header.split())
        w.writerows(rows)


def read(path):
    with path.open() as f:
        return list(csv.reader(f))


mem = {(m, int(n), int(s)): int(b) for m, n, s, count, b in read(root/'footprint.csv')}
assert len(mem) == 26
cells = {}
for path in sorted((root/'out').glob('*.csv')):
    phases = read(path)
    assert [r[5] for r in phases] == ['fill', 'uniform', 'logRank', 'rotate', 'pressure', 'retry'], path
    m, n, sec = phases[0][:3]
    assert all(r[:3] == [m, n, sec] for r in phases)
    n, sec = int(n), int(sec)
    b = mem[m, n, sec if m == 'packed' else 86400]
    fill, uni, skew, rotation, pressure, retry = phases
    assert int(fill[6]) == n and int(pressure[6]) == n//5
    assert int(rotation[6]) == (10000000 if n == 100000000 else 1000000)
    unsafe = sum(int(r[9]) for r in phases)
    assert (unsafe > 0) == (m == 'lru'), path
    if m in ('ring', 'map', 'bucket'):
        assert int(fill[8]) == int(rotation[8]) == 0
    # All axes minimized, within one size and policy. Exclude unsafe runs.
    axes = (b, int(fill[8]), int(rotation[8]), float(rotation[11]), int(rotation[12]),
            int(pressure[8]), int(pressure[12]))
    metrics = [round(b/n, 5), int(fill[7]), int(rotation[6]), int(rotation[8]),
               rotation[10], rotation[11], rotation[12], pressure[7], pressure[12],
               uni[12], skew[12], sum(int(r[6]) for r in (uni, skew, retry)), unsafe]
    cells[n, sec, m] = axes, metrics
assert len(cells) == 59
rows = []
for (n, sec, m), (axes, metrics) in sorted(cells.items()):
    dominated = any(all(x <= y for x, y in zip(other, axes)) and other != axes
                    for (size, horizon, name), (other, data) in cells.items()
                    if (size, horizon) == (n, sec) and not data[-1])
    rows.append([m, n, sec, *metrics, 'unsafe' if metrics[-1] else 'no' if dominated else 'yes'])
save('frontier.csv', 'arm n seconds B_per_offer fillGrants rotated rotateDenied wallNs cpuNs p99Ns '
     'pressureGrants pressureP99Ns uniformP99Ns logRankP99Ns retries unsafe pareto', rows)

sets = defaultdict(lambda: defaultdict(int))
with (root/'final.csv').open() as f:
    for r in csv.DictReader(f):
        dest = sets[r['state'], r['shape'], r['arm'], r['round']]
        for k in list(r)[5:]:
            dest[k] += int(r[k])
assert len(sets) == (256*10+64*2)*7
groups = defaultdict(list)
for (state, shape, arm, tick), r in sets.items():
    assert r['unsafe'] == 0
    v, a = r['verifiedGood'] + r['verifiedBad'], r['openGood'] + r['openBad']
    assert v+a <= 100
    if arm.startswith('floor'):
        assert a <= 40
        if state != 'pressure' and shape != 'splitArrival':
            v0, a0 = dict(quiet=(40,20), rotating=(85,415), shift=(95,5), flood=(60,3040),
                          openOnly=(0,100), anonymous=(0,1000), compromised=(160,40),
                          repeat=(85,16), indebted=(85,15))[shape]
            x = min(v0, 100-min(a0,40,int(arm[5:])))
            y = min(a0,40-max(0,x-60))
            assert (v, a) == (x, y), (shape, tick, arm, v, a, x, y)
    groups[state, shape, arm].append(r)
rows = []
for key, group in sorted(groups.items()):
    size = len(group)
    assert size == (256 if key[0] == 'spare' else 64)
    good = [r['verifiedGood']+r['openGood'] for r in group]
    def avg(k):
        return round(sum(r[k] for r in group)/size, 4)
    rows.append([*key, size, avg('offered'), avg('demand'), round(sum(good)/size,4),
                 avg('verifiedGood'), avg('openGood'), avg('openBad'), avg('verifiedBad'),
                 avg('keyRefused'), round(avg('cpuNs')/avg('offered'),2),
                 sorted(r['wallNs'] for r in group)[math.ceil(.99*size)-1]])
save('goodput.csv', 'state mix arm sets offered legitimate good verifiedGood openGood openBad verifiedBad '
     'keyRefused cpuPerOfferNs p99SetNs', rows)
stock = []
for limit in (-1, 2000000):
    data = read(root/f'stock-{limit}.csv')
    assert [r[1] for r in data] == ['attack','legitimate','recovered']
    assert all(int(r[-2]) == 0 for r in data)
    if limit > 0:
        assert int(data[0][6])+int(data[1][6]) <= limit
    stock.extend(data)
save('headroom.csv', 'limit phase sets offeredV offeredOpen grantedV grantedOpen keyDenied unsafe p99SetNs', stock)
print('Validated', len(cells), 'cells and', len(sets), 'arm/set pairs.')
