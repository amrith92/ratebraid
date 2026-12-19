from pathlib import Path
import csv
out=open('phases.csv','w')
w=csv.writer(out)
w.writerow('mode grace slots workers phase new_offers new_ok fresh_pct hot_offers hot_ok hot_pct worst_hot_pct forced_retries unsafe ms_per_period'.split())
for f in sorted(Path('rolling').glob('*.csv')):
 rr=list(csv.DictReader(f.open()))
 assert len(rr)==16
 m,g,n,x,press=f.stem.split('-')
 for label,series in ([('steady',rr)] if press=='false' else [('pre',rr[:5]),('peak',rr[5:9]),('first',rr[9:10]),('recovered',rr[10:])]):
  def total(key):return sum(int(r[key]) for r in series)
  assert total('unsafe')==0
  w.writerow([m,g,n,x,label,total('new_offers'),total('new_ok'),round(100*total('new_ok')/total('new_offers'),6), total('return_offers'),total('return_ok'),round(100*total('return_ok')/total('return_offers'),6),round(min(100*int(r['return_ok'])/int(r['return_offers']) for r in series),6),total('blocked'),total('unsafe'),round(total('elapsed_ns')/1e6/len(series),2)])
