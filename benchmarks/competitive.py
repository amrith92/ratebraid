"""Launch one JVM per trace, preserving adverse rows and checking exact controls."""
import csv
import itertools
from pathlib import Path
import random
import subprocess
import sys

def run(jar, output, count, keys, seeds):
    output.mkdir(parents=True, exist_ok=False)
    with (output / 'traces.csv').open('w', newline='') as f:
        writer = None
        for seed, shape in itertools.product(range(42, 42 + seeds), ['hot', 'uniform', 'rotation']):
            engines = ['ratebraid', 'bucket4j', 'exact']
            random.Random(seed + len(shape)).shuffle(engines)
            controls = set()
            arrivals = set()
            for engine in engines:
                cmd = ['java', '-ea', '-Xmx2g', '-XX:+UseSerialGC', '-cp', str(jar),
                       'io.ratebraid.benchmarks.CompetitiveReplay', engine, shape, str(count), str(keys), str(seed)]
                result = subprocess.run(cmd, stdout=subprocess.PIPE, text=True)
                raw = output / f'{seed}-{shape}-{engine}.csv'
                raw.write_text(result.stdout)
                result.check_returncode()
                row, = csv.DictReader(result.stdout.splitlines())
                if writer is None:
                    writer = csv.DictWriter(f, fieldnames=row.keys())
                    writer.writeheader()
                arrivals.add((row['attempts'], row['keys'], row['inputHash']))
                writer.writerow(row)
                f.flush()
                if engine != 'ratebraid':
                    controls.add((row['decisionHash'], row['allowed'], row['legitimateAllowed']))
            if len(arrivals) != 1:
                raise ValueError(f'arrival mismatch for {shape} seed {seed}')
            if len(controls) != 1:
                raise ValueError(f'control mismatch for {shape} seed {seed}')

if __name__ == '__main__':
    jar, output, count, keys, seeds = sys.argv[1:]
    run(Path(jar), Path(output), int(count), int(keys), int(seeds))
