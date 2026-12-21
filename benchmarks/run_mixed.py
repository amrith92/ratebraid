"""Reproduce matched contention trials with the previous and candidate JMH jars."""
import json
from pathlib import Path
import subprocess
import sys


def run(old, new, folder, cpus):
    folder.mkdir(parents=True)
    for scenario in ['grant8', 'grant4', 'pair8', 'pair4', 'mixed']:
        threads = 4 if scenario.endswith('4') else 8
        cores = ','.join(cpus[:threads])
        if len(set(cpus[:threads])) != threads:
            raise ValueError('supply eight distinct CPU ids')
        if scenario.startswith('grant'):
            cases = [('old', old, 'atomic'), ('new', new, 'atomic'), ('locked', new, 'ratebraid')]
            method = 'CompetitiveBenchmark.admission'
            common = ['-p', 'allow=true']
        elif scenario.startswith('pair'):
            cases = [('old', old, ''), ('new', new, '')]
            method = 'AdmissionPathBenchmark.boundComposite'
            common = []
        else:
            cases = [(engine, new, engine) for engine in ('atomic', 'locked', 'bucket4j', 'resilience4j')]
            method = 'MixedAdmissionBenchmark.admission'
            common = ['-p', 'fundedPercent=10,50,90']
        for block in range(5):
            shift = block % len(cases)
            order = cases[shift:] + cases[:shift]
            for name, jar, engine in order:
                prefix = folder / f'{scenario}-{block}-{name}'
                print(prefix, flush=True)
                params = ['-p', 'engine=' + ('ratebraid' if engine == 'locked' else engine)] if engine else []
                cmd = ['taskset', '-c', cores, 'java', '-jar', jar, '.*' + method + '$', *params, *common,
                       '-t', str(threads), '-bm', 'sample,thrpt', '-tu', 'ns', '-f', '1', '-wi', '2',
                       '-i', '3', '-w', '300ms', '-r', '300ms', '-prof', 'gc', '-foe', 'true',
                       '-jvmArgsAppend', '-Xms512m -Xmx512m -XX:+UseSerialGC -Dratebraid.benchmark.engine=fixed',
                       '-rf', 'json', '-rff', str(prefix.with_suffix('.json'))]
                with prefix.with_suffix('.log').open('w') as output:
                    subprocess.run(cmd, stdout=output, stderr=subprocess.STDOUT, check=True)
                rows = json.loads(prefix.with_suffix('.json').read_text())
                if len(rows) != (6 if scenario == 'mixed' else 2) or {r['mode'] for r in rows} != {'sample', 'thrpt'}:
                    raise ValueError('incomplete JMH results')


if __name__ == '__main__':
    run(sys.argv[1], sys.argv[2], Path(sys.argv[3]), sys.argv[4].split(','))
