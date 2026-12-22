"""Flatten paired scored observations for charting, preserving the original files."""
from pathlib import Path
import csv,sys
w=csv.writer(sys.stdout,lineterminator='\n')
w.writerow(['population','placement_seed','guard_stride','arm','pass_1based','initial_refusals','initially_refused_served','recovered_percent','scored_denials','denials_including_topups','previous_winners_lost','reachable_bytes','p50_us','p99_us','p999_us','max_ms'])
for file in sorted(Path('raw').glob('1*.csv')):
    arm={'ref':'compacting','paired':'witness reserve','legacy':'previous reserve'}[file.stem.split('-')[-1]]
    with file.open() as f:
        for row in csv.DictReader(s for s in f if not s.startswith('[')):
            r={k:int(v) for k,v in row.items()}
            w.writerow([r['n'],r['salt'],r['step'],arm,r['pass']+1,r['initialMiss'],r['recovered'],
                format(100*r['recovered']/r['initialMiss'],'.5f') if r['pass'] else '',r['denied'],r['extras'],r['previousLost'],r['bytes'],
                r['p50']/1e3,r['p99']/1e3,r['p999']/1e3,r['max']/1e6])
