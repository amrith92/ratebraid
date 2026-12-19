from pathlib import Path
s=Path('Ready.java').read_text().replace('public class Ready','public class Rolling')
s=s.replace('int width=WIDTH[arm],count=0;','int distance=WIDTH[arm],width=1,count=0;')
s=s.replace('                    long wait=owned.dispatchNanos','''                    if(distance>1 && i+distance<count)owned.prefetch(key[i+distance],key[i+distance/2]);
                    long wait=owned.dispatchNanos''')
s=s.replace('width,offered','lead,offered').replace('from start of the containing','from the hint for later keys in this').replace('window to the callback','step to its own callback')
Path('Rolling.java').write_text(s)
