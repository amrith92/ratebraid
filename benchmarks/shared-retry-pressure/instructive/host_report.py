import csv, sys
from pathlib import Path
def load(p):return list(csv.DictReader(p.open()))
path=Path(sys.argv[1])
def emit(*a):print(','.join(map(str,a)))
emit('arm','cpu','round','stealMs','runqueueUs','callP99Ns','scheduledP99Ns','lateStarts','largestCallNs','largestGapNs','events10ms','withSteal','missed','decisionHash')
for d in sorted(path.glob('*-*')):
 host=load(d/'host.csv')
 ev=load(d/'events.csv')
 arm,cpu=d.name.split('-')
 for row in load(d/'times.csv'):
    t0=int(row['baseNs']);t1=t0+int(row['elapsedNs'])
    def ticks(t):return max(int(x['steal']) for x in host if int(x['time'])<=t)
    def steal(l,r):return round(1000*(ticks(r)-ticks(l))/int(host[0]['hz']),3)
    events=[(int(e['begin']),int(e['end'])) for e in ev if e['round']==row['round'] and int(e['end'])-int(e['begin'])>=10000000]
    durations=[steal(a-3000000,b+5000000) for a,b in events]
    emit(arm,cpu,row['round'],steal(t0,t1),int(row['queueWaitNs'])//1000,row['call99'],row['fromDue99'],row['late'],row['callMax'],row['gapMax'],len(events),sum(v>0 for v in durations),row['missed'],row['hash'])
