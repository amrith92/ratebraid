"""Check the complete experiment and emit one independent summary per case."""
import csv
import json
import math
from pathlib import Path
from statistics import mean, median, stdev
import sys

CASES = {'jmh': ('pair4', 'pair8'), 'timing': ('route4', 'route8', 'stripe8'), 'paced': ('low8', 'high8')}


def require(condition, error):
    if not condition:
        raise ValueError(error)


def jmh(path, workers):
    rows = json.loads(path.read_text())
    require(len(rows) == 2 and {r['mode'] for r in rows} == {'thrpt', 'sample'}, path)
    for r in rows:
        require(r['benchmark'].endswith('AdmissionPathBenchmark.boundComposite')
                and r['threads'] == workers and r['forks'] == 1
                and r['measurementIterations'] == 4 and r['warmupIterations'] == 3
                and r['warmupTime'] == r['measurementTime'] == '400 ms'
                and '-Dratebraid.benchmark.engine=fixed' in r['jvmArgs'], path)
        aux = r['secondaryMetrics']
        require(aux['denied']['rawData'] == [[0] * 4] and min(aux['allowed']['rawData'][0]) > 0, path)
    m = {r['mode']: r['primaryMetric'] for r in rows}
    require(m['thrpt']['scoreUnit'] == 'ops/ns' and m['sample']['scoreUnit'] == 'ns/op', path)
    bins = [pair for it in m['sample']['rawDataHistogram'][0] for pair in it]
    size = sum(n for _, n in bins)
    require(size > 0 and math.isclose(mean(m['thrpt']['rawData'][0]), m['thrpt']['score']), path)
    result = {'millionPerSec': m['thrpt']['score'] * 1000}
    for q in ('50.0', '99.0', '99.9', '99.99'):
        result['p' + q + 'ns'] = m['sample']['scorePercentiles'][q]
    for limit in (10, 50, 100, 500, 1000):
        result[f'sample{limit}usPpm'] = 1e6 * sum(n for ns, n in bins if ns >= limit * 1000) / size
    return result


def timing(path, workers):
    stages = ('call', 'routeWait', 'stripeTry', 'fallback', 'bothHeld', 'routeHeld', 'unlock', 'outside')
    limits = ('10000', '50000', '100000', '500000', '1000000')
    values = {w: {} for w in range(-1, workers)}
    with path.open() as src:
        for w, tag, key, *fields in csv.reader(src):
            item = values[int(w)]
            require(len(fields) == 6 and key not in item and
                    ((tag == 'stage' and key in stages) or (tag == 'deadline' and key in limits)), path)
            item[key] = list(map(int, fields))
    merged = values[-1]
    for item in values.values():
        require(set(item) == set(stages + limits), path)
        calls, elapsed, *_, retries = item['call']
        require(calls > 0 and 0 <= retries <= calls, path)
        for stage in stages:
            count, total, p50, p99, p999, misses = item[stage]
            require(count == calls and misses == retries and total >= 0 and 0 <= p50 <= p99 <= p999, path)
        require(item['routeHeld'][1] == item['bothHeld'][1] + item['stripeTry'][1], path)
        require(sum(item[k][1] for k in ('routeWait', 'routeHeld', 'fallback', 'unlock', 'outside'))
                == elapsed, path)
        previous = calls
        for k in limits:
            bad, *reasons = item[k]
            require(0 <= bad <= previous and all(0 <= x <= bad for x in reasons), path)
            previous = bad
    for k in stages + limits:
        for j in ((0, 1, 5) if k in stages else range(6)):
            require(merged[k][j] == sum(values[w][k][j] for w in range(workers)), path)
    work = [values[w]['call'][0] for w in range(workers)]
    calls = sum(work)
    result = {'jain': calls ** 2 / (workers * sum(x*x for x in work)),
              'fallbackPpm': 1e6 * merged['call'][5] / calls,
              'waitSharePct': 100 * merged['routeWait'][1] / merged['call'][1]}
    for stage in stages:
        _, total, p50, p99, p999, _ = merged[stage]
        result.update({stage + 'MeanNs': total / calls, stage + 'P50ns': p50,
                       stage + 'P99ns': p99, stage + 'P999ns': p999})
    for limit in limits:
        bad, *reasons = merged[limit]
        prefix = f'miss{int(limit)//1000}us'
        result[prefix + 'Ppm'] = 1e6 * bad / calls
        for component, n in zip(('Wait', 'Held', 'Fallback', 'Unlock', 'Outside'), reasons):
            result[prefix + component + 'Pct'] = 100 * n / bad if bad else None
    return result


def paced(path, rate):
    with path.open() as src:
        rows = list(csv.DictReader(src))
    require([r['stage'] for r in rows] == ['late', 'call', 'scheduled'], path)
    require(len({r['elapsedNanos'] for r in rows}) == 1, path)
    result = {}
    for r in rows:
        calls = int(r['calls'])
        prefix = r['stage']
        require(calls == 2 * rate and int(r['elapsedNanos']) >= 2_000_000_000 - 1_000_000_000 // rate - 1, path)
        for q in ('p50ns', 'p99ns', 'p999ns'):
            result[prefix + q] = int(r[q])
        previous = calls
        for key in ('at100us', 'at500us', 'at1ms'):
            count = int(r[key])
            require(0 <= count <= previous, path)
            previous = count
            result[prefix + key + 'Ppm'] = count * 1e6 / calls
    for key in ('at100usPpm', 'at500usPpm', 'at1msPpm'):
        missed = result['scheduled' + key]
        require(missed >= max(result['late' + key], result['call' + key]), path)
        result['crossedDuringCall' + key] = missed - result['late' + key]
    return result


def report(folder):
    cfg = json.loads((folder/'metadata.json').read_text())
    blocks = cfg['blocks']
    summary = []
    raw = []
    for mode in cfg['modes']:
        for case in CASES[mode]:
            data = {}
            for b in range(blocks):
                for arm in ('before', 'after'):
                    key = f'{case}-{b}-{arm}'
                    if mode == 'jmh':
                        values = jmh(folder/(key+'.json'), int(case[-1]))
                    elif mode == 'timing':
                        values = timing(folder/(key+'.csv'), int(case[-1]))
                    else:
                        values = paced(folder/(key+'.csv'), 250000 if case == 'low8' else 750000)
                    for metric, score in values.items():
                        raw.append([case, b, arm, metric, score])
                        data.setdefault(metric, {'before': [], 'after': []})[arm].append(score)
            for name, arms in data.items():
                old, new = arms['before'], arms['after']
                if None in old + new:
                    continue
                base = [case, name, median(old), median(new), sum(y < x for x, y in zip(old, new))]
                estimates = ['', '', '']
                if blocks == 6 and min(old + new) > 0:
                    changes = [math.log(y / x) for x, y in zip(old, new)]
                    delta = 2.570582 * stdev(changes) / math.sqrt(blocks)
                    estimates = [math.exp(mean(changes) + v) for v in (0, -delta, delta)]
                summary.append(base + estimates)
    for target, header, rows in [('summary', 'case metric before after lowerBlocks ratio low95 high95', summary),
                                 ('per-block', 'case block arm metric score', raw)]:
        with (folder/(target+'.csv')).open('w', newline='') as dest:
            writer = csv.writer(dest)
            writer.writerow(header.split())
            writer.writerows(rows)


if __name__ == '__main__':
    report(Path(sys.argv[1]))
