"""Paired forks with separate uninstrumented calls and instrumented lock diagnostics."""
import csv
import os
from pathlib import Path
import random
import subprocess as sp
import sys


def run(dest, cpus, blocks):
    dest.mkdir(exist_ok=False)
    if len(cpus) != 8 or len(set(cpus)) != 8 or not set(cpus) <= os.sched_getaffinity(0):
        raise ValueError("select eight distinct available logical CPUs")
    if blocks <= 0:
        raise ValueError("positive block count required")
    cases = [(w, s, 0) for w in [4, 8] for s in
             ['funded', 'balanced', 'skewed', 'bursty', 'adversarial', 'rotating', 'diagnostic']]
    cases += [(8, 'balanced', 120000), (8, 'adversarial', 960000), (8, 'rotating', 960000)]
    rng = random.Random(1913)
    order = {c: rng.randrange(2) for c in cases}
    with (dest / 'trials.csv').open('w') as output:
        writer = None
        for b in range(blocks):
            rng.shuffle(cases)
            for w, shape, offer in cases:
                arms = ['base', 'fast']
                if (b + order[w, shape, offer]) % 2:
                    arms.reverse()
                for arm in arms:
                    tag = f'{w}-{shape}-{offer}-{b}-{arm}'
                    print(tag, flush=True)
                    command = ['taskset', '-c', ','.join(map(str, cpus[:w])), 'java', '-Xms512m',
                               '-Xmx512m', '-XX:+UseSerialGC', '-XX:-UsePerfData', '-cp']
                    if shape == 'diagnostic':
                        command += [f'diag-{arm}:{arm}.jar', 'io.ratebraid.core.PairTiming', str(w)]
                    else:
                        command += [f'classes:{arm}.jar', 'io.ratebraid.core.LedgerTrial', str(w), shape, str(offer)]
                    raw = sp.check_output(command, text=True, timeout=60)
                    (dest / (tag + '.csv')).write_text(raw)
                    if shape == 'diagnostic':
                        if raw.count('-1,stage,routeHeld,') != 1:
                            raise ValueError(tag)
                        continue
                    row, = csv.DictReader(raw.splitlines())
                    if (int(row['calls']) != sum(map(int, row['workers'].split('/')))
                            or int(row['useful']) > int(row['grants'])
                            or (offer and int(row['calls']) != 2 * offer)):
                        raise ValueError(tag)
                    record = dict(n=w, shape=shape, offer=offer, block=b, arm=arm, **row)
                    if writer is None:
                        writer = csv.DictWriter(output, fieldnames=record)
                        writer.writeheader()
                    writer.writerow(record)
                    output.flush()


if __name__ == '__main__':
    run(Path(sys.argv[1]), list(map(int, sys.argv[2].split(','))), int(sys.argv[3]))
