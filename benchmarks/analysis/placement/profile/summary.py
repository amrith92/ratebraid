"""Compact the three hottest validated Instructive listings into a table of sampled PCs."""
import csv
import re
import sys
from pathlib import Path

def summarize(path):
    info=(path/'hotspots.txt').read_text()
    total,compiled=map(int,re.search(r'(\d+) samples of CPU time: (\d+) compiled',info).groups())
    if compiled<=0 or total<compiled:
        raise ValueError('invalid recording')
    with (path/'pcs.csv').open('w') as f:
        out=csv.writer(f,lineterminator='\n')
        out.writerow(['rank','method','compile_id','total','compiled','method_samples','offset','instruction','samples','pct_method','pct_all'])
        for rank in range(1,4):
            lines=(path/f'rank-{rank}.txt').read_text().splitlines()
            name=lines[0].split()[1].split('(')[0]
            cid,n=map(int,re.search(r'compile id (\d+),.*?, (\d+) samples?',lines[1]).groups())
            if n<=0 or n>compiled:
                raise ValueError('inconsistent sample count')
            rows=[]
            columns=next(x for x in lines if 'offset' in x and 'instruction' in x and 'count' in x)
            start=columns.index('instruction')
            for line in lines:
                m=re.search(r' (\d+)\s+[\d.]+%',line)
                if not m or not line.lstrip().startswith('+0x'):
                    continue
                offset=line.split()[0][1:]
                ins=line[start:].split('  ')[0]
                count=m.group(1)
                ins=re.sub(r'0x[0-9a-f]{10,}', '<address>', ins)
                rows.append((int(count),offset,ins))
            if not rows or sum(x[0] for x in rows)>n:
                raise ValueError(f'bad listing {rank}')
            for count,offset,ins in sorted(rows,reverse=True)[:8]:
                out.writerow([rank,name,cid,total,compiled,n,offset,ins,count,round(count*100/n,2),round(count*100/total,2)])
for root in sys.argv[1:]:
    summarize(Path(root))
