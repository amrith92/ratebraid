from pathlib import Path
exec(Path('figures.py').read_text().split("start('01-permit'")[0])
rows=read('matched.csv')
start('10-matched',480,'Who got through when a quarter of the names changed?', '10 MB per ledger   ·   64 seconds per permit   ·   two million eligible offers')
for pos,title in [(207,'Individual arrivals'),(483,'4 ms batches')]:
 txt(pos,128,title,18,ink,weight=700)
 for p in [0,50,100]:
  x=pos+1.76*p
  line(x,150,x,388,faint,1)
  txt(x,411,str(p)+'%',14,weak,'middle')
for j,(arm,label) in enumerate([('tag','Tag index'),('compact','Tag with compaction'),('quotient','Exact quotient'),('dense','Dense exact')]):
 y=177+j*62
 txt(19,y+6,label,16,ink,weight=700)
 for pos,clock,col in [(207,'ns',green),(483,'grid',rust)]:
  selected=[v for v in rows if v['clock']==clock and v['sec']=='64' and v['arm']==arm]
  assert len(selected)==2
  n=sum(int(v['new'])+int(v['returning']) for v in selected)
  val=n/20000
  box(pos,y-9,176,18,'#e5ebe5')
  box(pos,y-9,val*1.76,18,col)
  txt(pos+254,y+6,f'{val:.3f}%',16,col,'end',700)
 if j<3:line(20,y+31,741,y+31,faint)
txt(22,451,'Each column uses the same customer sequence. The first fill is excluded.',16,weak)
end()
