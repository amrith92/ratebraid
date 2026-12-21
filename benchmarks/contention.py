"""Run paired composition and independent-bucket tests on the same physical cores."""
import csv
import json
from math import exp, log, sqrt
from pathlib import Path
from statistics import mean, median, stdev
import os
import subprocess
import sys

BLOCKS = 6
CASES = {
    'pair4': ['prior', 'packed', 'candidate'],
    'pair8': ['prior', 'packed', 'candidate'],
    'mix4': ['prior', 'candidate', 'resilience4j', 'bucket4j'],
    'mix8': ['prior', 'candidate', 'resilience4j', 'bucket4j'],
    'grant8': ['prior', 'candidate', 'resilience4j'],
}


def run(folder, old, packed, new, cpus):
    folder.mkdir()
    if len(cpus) != 8 or len(set(cpus)) != 8 or not set(cpus) <= os.sched_getaffinity(0):
        raise ValueError('expected eight distinct available CPU ids')
    for block in range(BLOCKS):
        for case, engines in CASES.items():
            threads = int(case[-1])
            offset = (block // 2) % len(engines)
            order = engines[offset:] + engines[:offset]
            for name in order if block % 2 == 0 else reversed(order):
                key = f'{case}-{block}-{name}'
                print(key, flush=True)
                jar = {'prior': old, 'packed': packed}.get(name, new)
                engine = 'atomic' if name in ('prior', 'candidate') else name
                if case.startswith('pair'):
                    method, params = 'AdmissionPathBenchmark.boundComposite', []
                else:
                    mixed = case.startswith('mix')
                    method = ('MixedAdmissionBenchmark' if mixed else 'CompetitiveBenchmark') + '.admission'
                    params = ['-p', 'engine=' + engine, '-p', 'fundedPercent=90' if mixed else 'allow=true']
                cmd = ['taskset', '-c', ','.join(map(str, cpus[:threads])), 'java', '-jar', jar,
                       '.*' + method + '$', *params, '-t', str(threads), '-bm', 'thrpt,sample', '-tu', 'ns',
                       '-wi', '3', '-i', '4', '-w', '400ms', '-r', '400ms', '-f', '1', '-foe', 'true',
                       '-jvmArgsAppend', '-Xms512m -Xmx512m -XX:+UseSerialGC -Dratebraid.benchmark.engine=fixed',
                       '-rf', 'json', '-rff', str(folder / (key + '.json'))]
                with (folder / (key + '.log')).open('w') as out:
                    subprocess.run(cmd, stdout=out, stderr=subprocess.STDOUT, check=True, timeout=100)
                read(folder, case, block, name)


def read(folder, case, block, name):
    path = folder / f'{case}-{block}-{name}.json'
    rows = json.loads(path.read_text())
    if len(rows) != 2 or {r['mode'] for r in rows} != {'thrpt', 'sample'}:
        raise ValueError(path)
    for r in rows:
        if r['threads'] != int(case[-1]) or r['forks'] != 1:
            raise ValueError(path)
        if case.startswith('pair'):
            counters = r['secondaryMetrics']
            if (counters['allowed']['score'] <= 0 or counters['denied']['score'] != 0
                    or not r['benchmark'].endswith('AdmissionPathBenchmark.boundComposite')):
                raise ValueError(path)
        else:
            engine = 'atomic' if name in ('prior', 'candidate') else name
            condition = {'fundedPercent': '90'} if case.startswith('mix') else {'allow': 'true'}
            if r['params'] != {'engine': engine, **condition}:
                raise ValueError(path)
    metrics = {r['mode']: r['primaryMetric'] for r in rows}
    if metrics['thrpt']['scoreUnit'] != 'ops/ns' or metrics['sample']['scoreUnit'] != 'ns/op':
        raise ValueError(path)
    quantiles = metrics['sample']['scorePercentiles']
    return [1000 * metrics['thrpt']['score'], *(quantiles[k] for k in ['50.0', '99.0', '99.9', '99.99'])]


def report(folder):
    writer = csv.writer(sys.stdout)
    writer.writerow(['case', 'engine', 'Mops', 'p50ns', 'p99ns', 'p999ns', 'p9999ns',
                     'versus', 'rateRatio', 'rateLow', 'rateHigh', 'p99Ratio', 'p99Low', 'p99High',
                     'p999Ratio', 'p999Low', 'p999High'])
    for case, names in CASES.items():
        data = {n: [read(folder, case, b, n) for b in range(BLOCKS)] for n in names}
        for n, values in data.items():
            controls = ['prior']
            if n == 'candidate' and 'resilience4j' in names:
                controls.append('resilience4j')
            for control in controls:
                ratios = []
                for index in (0, 2, 3):
                    logs = [log(a[index] / b[index]) for a, b in zip(values, data[control])]
                    delta = 2.570582 * stdev(logs) / sqrt(BLOCKS)
                    ratios.extend(exp(mean(logs) + shift) for shift in (0, -delta, delta))
                writer.writerow([case, n, *(round(median(c), 4) for c in zip(*values)), control,
                                 *(round(x, 5) for x in ratios)])


if __name__ == '__main__':
    target = Path(sys.argv[1])
    if len(sys.argv) != 2:
        before, packed, after, placement = sys.argv[2:]
        run(target, before, packed, after, list(map(int, placement.split(','))))
    else:
        report(target)
