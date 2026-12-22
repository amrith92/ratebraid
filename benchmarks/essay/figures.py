from pathlib import Path
import math, csv, statistics, subprocess, html
from decimal import Decimal as D, ROUND_HALF_UP
base=Path('data')
def read(p):return list(csv.DictReader((base/p).open()))
ink='#17292d'; weak='#466067'; bg='#fcfbf6'; faint='#d8dfdb'; green='#006c61'; rust='#ac462b'; white='#ffffff'
W=764
def start(i,h,title,subtitle):
 global o,name,H
 name=i;H=h
 o=[f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {h}" width="{W}" height="{h}" role="img"><title>{html.escape(title)}</title><desc>{html.escape(subtitle)}</desc><rect width="100%" height="100%" fill="{bg}"/>']
 line(0,1,W,1,ink,3)
 txt(22,42,title,26,weight=700,face='Liberation Serif, Georgia, serif')
 txt(22,71,subtitle,17,weak)
 line(22,90,W-22,90)
def txt(x,y,t,size=19,c=ink,anchor='start',weight=400,face='Liberation Sans, Arial, sans-serif'):
 o.append(f'<text x="{x}" y="{y}" font-family="{face}" font-size="{size}" font-weight="{weight}" fill="{c}" text-anchor="{anchor}">{html.escape(str(t))}</text>')
def line(x,y,X,Y,c=faint,w=1.5,dash='none'):
 o.append(f'<path d="M{x} {y} L{X} {Y}" stroke="{c}" stroke-width="{w}" stroke-dasharray="{dash}" fill="none"/>')
def box(x,y,w,h,c,stroke='none',s=1.6):
 o.append(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" fill="{c}" stroke="{stroke}" stroke-width="{s}"/>')
def dot(x,y,r,c,stroke='none',s=1.5):
 o.append(f'<circle cx="{x}" cy="{y}" r="{r}" fill="{c}" stroke="{stroke}" stroke-width="{s}"/>')
def arrow(x,y,X,Y):
 line(x,y,X,Y,ink,1.7)
 for j in (-1,1):line(X,Y,X-8,Y+4*j,ink,1.7)
def end():
 line(0,H-1,W,H-1,ink,2)
 p=Path('assets')/name
 p.with_suffix('.svg').write_text(''.join(o)+'</svg>')
def pct(v):
 a=D(str(v)).quantize(D('0.01'),rounding=ROUND_HALF_UP)
 return ('%.2f'%a).rstrip('0').rstrip('.')+'%'
