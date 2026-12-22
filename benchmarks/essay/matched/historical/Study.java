import java.util.*;
class Study {
 static long mix(long z){z=(z^(z>>>30))*0xbf58476d1ce4e5b9L;z=(z^(z>>>27))*0x94d049bb133111ebL;return z^(z>>>31);}
 static long seed;
 static long key(int i){return mix(seed+i);}
 static class Hist{
  long[] bins=new long[100001];long n,worst,sum;
  void add(long dt){n++;bins[(int)Math.min(100000,dt)]++;worst=Math.max(worst,dt);sum+=dt;}
  int pct(int q){long left=(n*q+999)/1000;for(int i=0;i<bins.length;i++)if((left-=bins[i])<=0)return i;throw new Error();}
  String fmt(){return n+","+pct(500)+","+pct(990)+","+pct(999)+","+worst+","+bins[100000];}
 }
 static final long STEP=4_000_000L,PERIOD=64_000_000_000L;
 static final int GROUP=8000;
 static long time(int i){return (long)(i/GROUP)*STEP;}
 static Gate make(String mode,int n,long cap)throws Exception{
   if(mode.equals("tag"))return new Tag(Tag.slots(n,cap),Tag.width(n),2000000);
   if(mode.equals("old"))return new Tag(1048560,Tag.width(n),2000000);
   return Controls.make(mode,n,cap);
 }
 static void warm(String mode)throws Exception{
   Gate g=make(mode,1000000,10000000);
   for(int i=0;i<500000;i++){long k=key(i);g.get(k,time(i));if((i&31)==0)g.get(k,time(i));}
 }
 public static void main(String[] args)throws Exception{
  String mode=args[0];int n=Integer.parseInt(args[1]);seed=Long.parseLong(args[2]);
  long cap=n*Long.parseLong(args[3])/100;
  String pre=mode+","+n+","+seed+","+cap+",";
  warm(mode);
  Gate g=make(mode,n,cap);
  boolean[] live=new boolean[n];
  long bytes=Size.of(g); if(bytes>cap)throw new Error("cap "+bytes);
  System.err.println(pre+"initial="+bytes+" slots="+(g instanceof Tag t?mode.equals("old")?1048560:Tag.slots(n,cap):"-"));
  for(int phase=0;phase<2;phase++){
   Hist all=new Hist(),yes=new Hist(),no=new Hist();
   long late=0,dup=0,early=0,unsafe=0,prev=0,again=0;
   long start=System.nanoTime();
   for(int base=0;base<n;base+=GROUP){
    long now=time(base)+phase*PERIOD;
    int stop=Math.min(n,base+GROUP);
    if(phase==1)for(int i=base;i<stop;i+=64)if(live[i]){
      early++;if(g.get(key(i),now-1))throw new Error("premature "+i);
    }
    for(int i=base;i<stop;i++){
     long k=key(i);
     long t0=System.nanoTime();boolean ok=g.get(k,now);long dt=System.nanoTime()-t0;
     all.add(dt);(ok?yes:no).add(dt);
     if(live[i]){prev++;if(ok)again++;}
     if(ok){
       if(i>=9L*n/10)late++;
       if((i&63)==0){dup++;if(g.get(k,now))throw new Error("duplicate "+i);}
     }
     live[i]=ok;
    }
    if(stop%10000000==0)System.err.println(pre+"phase="+phase+" i="+stop+" served="+yes.n+" elapsed="+(System.nanoTime()-start)/1e9);
   }
   long wall=System.nanoTime()-start;
   long end=Size.of(g);if(end>cap)throw new Error("graph "+end);
   System.out.println(pre+phase+","+end+","+all.fmt()+","+yes.fmt()+","+no.n+","+late+","+dup+","+early+","+prev+","+again+","+wall);
   // Separate from the final N comparable offers. All top-ups have a
   // common timestamp within the second window. No new load at rollover.
   if(phase==1 && mode.equals("tag")){
     long total=yes.n;int j=n;
     while(total<n && j<n+n/100){if(g.get(key(j++),PERIOD+time(n-1)))total++;}
     System.err.println(pre+"simultaneous="+total+" extras="+(j-n)+" size="+Size.of(g));
   }
  }
 }
}
