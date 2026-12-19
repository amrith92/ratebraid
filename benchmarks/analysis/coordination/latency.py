"""Report separate JMH fork percentiles. Never pool percentiles as raw samples."""
import csv
import json
import sys
from pathlib import Path

data = {}
for path in sorted(Path(sys.argv[1]).glob('*.json')):
    engine, _, fork = path.stem.split('-')
    for row in json.loads(path.read_text()):
        metric = row['primaryMetric']
        assert metric['scoreUnit'] == 'ns/op' and row['mode'] == 'sample'
        name = row['benchmark'].split('.')[-1]
        setting = row.get('params', {}).get('requestsPerOwner', '-')
        key = (name, row['threads'], setting)
        data.setdefault(key, {})[engine+fork] = metric['scorePercentiles']['99.0']
assert len(data) == 7
out = csv.writer(sys.stdout, lineterminator='\n')
out.writerow(['method','threads','dwell','base1','trial1','base2','trial2','ratio1','ratio2'])
for key, d in sorted(data.items()):
    a,b,c,e = [d[k] for k in ('adaptive161','online1','adaptive162','online2')]
    out.writerow([*key,a,b,c,e,round(b/a,3),round(e/c,3)])
