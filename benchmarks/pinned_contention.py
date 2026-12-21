"""Block hot-key JMH cases by fork. Run under taskset on Linux for a fixed CPU set."""
import csv
import json
from pathlib import Path
import random
import statistics
import subprocess
import sys

ENGINES = ['ratebraid', 'fast', 'bucket4j', 'resilience4j']


def run(jar, output, threads):
    output.mkdir(parents=True)
    rng = random.Random(20261221)
    engines = ENGINES.copy()
    rng.shuffle(engines)
    with (output / 'measurements.csv').open('w', newline='') as stream:
        writer = csv.writer(stream)
        writer.writerow(['mode', 'threads', 'block', 'position', 'engine', 'allowed',
                         'p50Ns', 'p99Ns', 'p999Ns', 'opsPerSec', 'bytesPerOp', 'gcCount'])
        for mode in ['sample', 'thrpt']:
            for block in range(5):
                order = engines[block:] + engines[:block]
                if block == 4:
                    order = list(reversed(engines))
                for position, engine in enumerate(order):
                    prefix = output / f'{mode}-{block}-{engine}'
                    print(prefix, flush=True)
                    cmd = ['java', '-jar', jar, '.*CompetitiveBenchmark.admission$', '-p', 'engine=' + engine,
                           '-p', 'allow=false,true', '-t', str(threads), '-bm', mode,
                           '-tu', 'ns' if mode == 'sample' else 's', '-f', '1', '-wi', '2', '-i', '3',
                           '-w', '500ms', '-r', '500ms', '-prof', 'gc', '-foe', 'true',
                           '-jvmArgsAppend', '-Xms512m -Xmx512m -XX:+UseSerialGC',
                           '-rf', 'json', '-rff', str(prefix.with_suffix('.json'))]
                    with prefix.with_suffix('.log').open('w') as log:
                        subprocess.run(cmd, stdout=log, stderr=subprocess.STDOUT, check=True)
                    rows = json.loads(prefix.with_suffix('.json').read_text())
                    if len(rows) != 2 or {r['params']['allow'] for r in rows} != {'true', 'false'}:
                        raise ValueError('missing outcome')
                    for row in rows:
                        primary = row['primaryMetric']
                        secondary = {k.replace('·', '').lstrip(':'): v['score']
                                     for k, v in row['secondaryMetrics'].items()}
                        percentiles = primary['scorePercentiles']
                        samples = [percentiles[k] for k in ('50.0', '99.0', '99.9')] if mode == 'sample' else [''] * 3
                        writer.writerow([mode, threads, block, position, engine, row['params']['allow'],
                                         *samples, primary['score'] if mode == 'thrpt' else '',
                                         secondary['gc.alloc.rate.norm'], secondary['gc.count']])
                        stream.flush()


def summarize(output):
    with (output / 'measurements.csv').open() as f:
        rows = list(csv.DictReader(f))
    for allowed in ['false', 'true']:
        for engine in ENGINES:
            group = [r for r in rows if r['engine'] == engine and r['allowed'] == allowed]
            if any(sorted(r['block'] for r in group if r['mode'] == m) != list('01234')
                   for m in ('sample', 'thrpt')):
                raise ValueError('incomplete block')
            print(engine, allowed, *(round(statistics.median(float(r[k]) for r in group if r[k]
                  and (k != 'bytesPerOp' or r['mode'] == 'thrpt')), 3)
                  for k in ('p50Ns', 'p99Ns', 'p999Ns', 'opsPerSec', 'bytesPerOp')))


if __name__ == '__main__':
    if sys.argv[1] == 'summary':
        summarize(Path(sys.argv[2]))
    else:
        run(sys.argv[1], Path(sys.argv[2]), int(sys.argv[3]))
        summarize(Path(sys.argv[2]))
