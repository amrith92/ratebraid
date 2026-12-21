"""Summarize all five paired fork blocks. Read JMH output from run_mixed.py."""
import csv
import json
import math
from pathlib import Path
from statistics import mean, median, stdev
import sys


def summarize(folder):
    data = {}
    for path in sorted(folder.glob('*.json')):
        scenario, block, name = path.stem.split('-')
        for row in json.loads(path.read_text()):
            mode = row['mode']
            if row['threads'] != (4 if scenario.endswith('4') else 8) or row['forks'] != 1:
                raise ValueError(f'unexpected thread or fork count in {path}')
            percent = row.get('params', {}).get('fundedPercent', '100')
            metrics = row['primaryMetric']
            key = (scenario, percent, name, int(block), mode)
            if key in data or metrics['scoreUnit'] != {'sample': 'ns/op', 'thrpt': 'ops/ns'}[mode]:
                raise ValueError(f'duplicate row or unexpected unit in {path}')
            if scenario.startswith('pair') and row['secondaryMetrics']['denied']['score'] != 0:
                raise ValueError('unexpected denial on funded path')
            if mode == 'sample':
                data[key] = [metrics['scorePercentiles'][k] for k in ('50.0', '99.0', '99.9')]
            else:
                data[key] = [1e3 * metrics['score'], row['secondaryMetrics']['·gc.alloc.rate.norm']['score']]
    writer = csv.writer(sys.stdout)
    writer.writerow(['scenario', 'fundedPercent', 'engine', 'p50ns', 'p99ns', 'p999ns', 'Mops', 'BperOp',
                     'minP99ns', 'maxP99ns', 'p99Ratio', 'p99Low', 'p99High', 'rateRatio', 'rateLow', 'rateHigh'])
    expected = set()
    for scenario in ('grant4', 'grant8', 'pair4', 'pair8', 'mixed'):
        for percent in (('10', '50', '90') if scenario == 'mixed' else ('100',)):
            names = ['old', 'new']
            if scenario.startswith('grant'):
                names.append('locked')
            if scenario == 'mixed':
                names = ['locked', 'atomic', 'bucket4j', 'resilience4j']
            for name in names:
                values = []
                for block in range(5):
                    sample, rate = [(scenario, percent, name, block, m) for m in ('sample', 'thrpt')]
                    expected.update((sample, rate))
                    values.append(data[sample] + data[rate])
                p99 = [v[1] for v in values]
                summary = [median(column) for column in zip(*values)] + [min(p99), max(p99)]
                if name == names[0]:
                    control = values
                for index in (1, 3):
                    logs = [math.log(v[index] / c[index]) for v, c in zip(values, control)]
                    center = mean(logs)
                    band = 2.776445 * stdev(logs) / math.sqrt(len(logs))
                    summary.extend(math.exp(x) for x in (center, center - band, center + band))
                writer.writerow([scenario, percent, name, *(round(x, 5) for x in summary)])
    if expected != set(data):
        raise ValueError('unexpected observations')


if __name__ == '__main__':
    summarize(Path(sys.argv[1]))
