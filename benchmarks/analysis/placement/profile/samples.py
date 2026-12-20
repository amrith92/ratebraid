import sys,gzip,re,collections
from pathlib import Path
for mode in sys.argv[1:]:
 p=Path('profile')/mode
 ctr=collections.Counter()
 for block in gzip.open(p/'samples.gz','rt').read().split('jdk.ExecutionSample {'):
  hits=re.findall(r'io\.ratebraid\.core\.(\w+(?:\$\w+)?\.\w+)\(.*?\) line: (\d+)',block)
  if hits:ctr[hits[0]]+=1
 with open(p/'hot.csv','w') as o:
  print('innermost_core_frame,line,samples,percent',file=o)
  for (m,l),v in ctr.most_common():print(m,l,v,round(100*v/sum(ctr.values()),2),sep=',',file=o)
