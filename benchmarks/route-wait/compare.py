"""Paired route admission diagnostics on two externally built JMH jars."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import zipfile

HERE = Path(__file__).resolve().parent


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('out', type=Path)
    parser.add_argument('before', type=Path)
    parser.add_argument('after', type=Path)
    parser.add_argument('cpus', help='eight distinct allowed CPUs, comma separated')
    parser.add_argument('--blocks', type=int, default=6)
    parser.add_argument('--suite', choices=['all', 'jmh', 'timing', 'paced'], default='all')
    args = parser.parse_args()
    cpus = list(map(int, args.cpus.split(',')))
    if len(cpus) != 8 or len(set(cpus)) != 8 or not set(cpus) <= os.sched_getaffinity(0):
        parser.error("Select eight distinct CPUs in the process affinity set")
    if args.blocks < 1:
        parser.error("positive block count required")
    jars = {'before': args.before.resolve(), 'after': args.after.resolve()}
    if args.suite in ('all', 'timing'):
        # The overlay replaces this class and its nested classes. It must not mask
        # a real implementation difference between the two jars.
        def limiter_classes(jar):
            with zipfile.ZipFile(jar) as archive:
                prefix = 'io/ratebraid/core/RatebraidLimiter'
                return {n: archive.read(n) for n in archive.namelist()
                        if n == prefix + '.class' or n.startswith(prefix + '$')}

        original = limiter_classes(jars['before'])
        if not original or original != limiter_classes(jars['after']):
            parser.error('Timing requires identical RatebraidLimiter bytecode in both jars')
    dest = args.out.resolve()
    dest.mkdir()
    classes = dest / 'paced-classes'
    modes = ['jmh', 'timing', 'paced'] if args.suite == 'all' else [args.suite]
    if 'paced' in modes:
        subprocess.run(['javac', '-proc:none', '-cp', str(jars['after']), '-d', str(classes),
                        str(HERE / 'PacedPair.java')], check=True)
    if 'timing' in modes:
        for arm, jar in jars.items():
            subprocess.run([sys.executable, str(HERE / 'instrument.py'), str(jar),
                            str(dest / ('diag-' + arm))], check=True)
    opts = ['-Xms512m', '-Xmx512m', '-XX:+UseSerialGC']
    meta = {'cpus': cpus, 'blocks': args.blocks, 'modes': modes,
            'sha256': {k: hashlib.sha256(j.read_bytes()).hexdigest() for k, j in jars.items()},
            'java': subprocess.check_output(['java', '-version'], stderr=subprocess.STDOUT, text=True)}
    (dest / 'metadata.json').write_text(json.dumps(meta, indent=2))
    for b in range(args.blocks):
        for mode in modes:
            cases = {'jmh': ['pair4', 'pair8'], 'timing': ['route4', 'route8', 'stripe8'],
                     'paced': ['low8', 'high8']}[mode]
            for case in cases:
                workers = int(case[-1])
                prefix = ['taskset', '-c', ','.join(map(str, cpus[:workers])), 'java']
                for arm in (list(jars) if b % 2 == 0 else list(reversed(jars))):
                    jar = str(jars[arm])
                    key = f'{case}-{b}-{arm}'
                    print(key, flush=True)
                    if mode == 'jmh':
                        cmd = [*prefix, '-jar', jar, '.*AdmissionPathBenchmark.boundComposite$',
                               '-t', str(workers), '-bm', 'thrpt,sample', '-tu', 'ns',
                               '-wi', '3', '-i', '4', '-w', '400ms', '-r', '400ms', '-f', '1',
                               '-foe', 'true', '-jvmArgsAppend', ' '.join(opts + ['-Dratebraid.benchmark.engine=fixed']),
                               '-rf', 'json', '-rff', str(dest / (key + '.json'))]
                    elif mode == 'timing':
                        cp = str(dest / ('diag-' + arm)) + os.pathsep + jar
                        cmd = [*prefix, *opts, '-cp', cp, 'io.ratebraid.core.PairTiming', str(workers)]
                        if case.startswith('stripe'):
                            cmd.append('stripe')
                    else:
                        cmd = [*prefix, *opts, '-cp', str(classes) + os.pathsep + jar,
                               'io.ratebraid.benchmarks.PacedPair', str(workers),
                               '250000' if case == 'low8' else '750000']
                    ext = '.log' if mode == 'jmh' else '.csv'
                    with (dest / (key + ext)).open('w') as out:
                        subprocess.run(cmd, stdout=out, check=True, timeout=120)


if __name__ == '__main__':
    main()
