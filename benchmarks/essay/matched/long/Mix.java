import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.util.*;
import java.util.concurrent.locks.LockSupport;
public class Mix {
 static final int N=1_000_000; static final long CAP=10_000_000, GRID=4000000;
 static long period,seed; static boolean grid;
 static long mix(long z){z=(z^(z>>>30))*0xbf58476d1ce4e5b9L;z=(z^(z>>>27))*0x94d049bb133111ebL;return z^(z>>>31);}
 interface Gate {boolean get(long k,long t);}
 static class Staged implements Gate {
  final RatebraidLimiter.Budget account,root;
  final RatebraidLimiter.AdmissionBatch batch;
  Staged(boolean tag,int slots){
   var b=RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4,512).withShardCapacity(16384)
       .withSegmentedExactMemory(1024,1024,64).withStagedAdmission(2,1200);
   if(tag)b.withIndexedOverflow(slots,true);
   var l=b.build();batch=l.newBatch();
   var p=new LimitPolicy("account",1e9/period,1,60);
   account=tag?l.bind(p):l.bindQuotient(p,slots,grid?(int)GRID:0);
   root=l.bindPinned(new LimitPolicy("root",10000000,2000000,60),1);
  }
  public boolean get(long k,long t){batch.add(account,k);batch.add(root,1);return batch.checkNanos(t)==0;}
 }
 // One owner, one account namespace. 92% cap and four sweeps as in Extra.Dense.
 // Drop the redundant scope. Also allow immediate reuse of an expired probe.
 static class Dense implements Gate {
  final int len,max; int cursor,live; long finish;
  final long[] keys; final char[] ticks; final int[] low;final byte[] high;
  Dense(int n){len=n;max=n*92/100;keys=new long[n];ticks=grid?new char[n]:null;
   low=grid?null:new int[n];high=grid?null:new byte[n];}
  long due(int i){return grid?ticks[i]:((high[i]&255L)<<32)|Integer.toUnsignedLong(low[i]);}
  void put(int i,long k,long d){keys[i]=k;if(grid)ticks[i]=(char)d;else{low[i]=(int)d;high[i]=(byte)(d>>>32);}}
  int home(long k){return (int)(((mix(k)>>>32)*len)>>>32);}
  int next(int i){return i+1==len?0:i+1;}
  int dist(int i,int j){return j>=i?j-i:len-i+j;}
  void remove(int i){
   for(int j=next(i);keys[j]!=0;j=next(j)){
    int h=home(keys[j]);if(dist(h,i)<dist(h,j)){put(i,keys[j],due(j));i=j;}
   }
   keys[i]=0;live--;
  }
  public boolean get(long k,long t){
   long root=Math.max(finish,t)+100;
   if(root-t>200000000L)return false;
   long now=grid?t/GRID:t, exp=now+(grid?period/GRID:period);
   if(k==0 || (grid?t%GRID!=0||exp>65535:exp>=(1L<<40)))throw new AssertionError("range");
   for(int a=0;a<4;a++){if(keys[cursor]!=0&&due(cursor)<=now)remove(cursor);cursor=next(cursor);}
   int i=home(k),free=-1;
   while(keys[i]!=0){
    if(keys[i]==k){if(due(i)>now)return false;free=i;break;}
    if(free<0&&due(i)<=now)free=i;
    i=next(i);
   }
   if(free<0){if(live>=max)return false;free=i;live++;}
   put(free,k,exp);finish=root;return true;
  }
 }
 static class Hist {
  final int[] h=new int[127000];long n,max;
  void add(long x){
   int b=x<100000?(int)x:x<10000000?100000+(int)(x/1000):Math.min(126999,110000+(int)(x/1000000));
   h[b]++;n++;max=Math.max(max,x);
  }
  long pct(int p){long q=(p*n+999)/1000;for(int i=0;i<h.length;i++)if((q-=h[i])<=0)return i<100000?i:i<110000?(i-100000)*1000L:(i-110000)*1000000L;throw new AssertionError();}
 }
 static Gate gate(String mode){
  return switch(mode){
   case "dense" -> new Dense((int)(CAP-512)/(grid?10:13));
   case "quotient" -> new Staged(false,(int)((CAP-68000)*32/(grid?257:385)));
   default -> new Staged(true,1157728);
  };
 }
 static long time(int i){long v=i*(period/N);return grid?v/GRID*GRID:v+137;}
 public static void main(String[] args)throws Exception {
  String mode=args[0];grid=args[1].equals("grid");period=Long.parseLong(args[2])*1000000000L;seed=Long.parseLong(args[3]);
  if((mode.equals("compact"))!=("compact".equals(System.getenv("EXTRA"))))throw new AssertionError("classpath");
  String pre=String.join(",",args)+",";
  Gate warm=gate(mode);
  for(int i=0;i<250000;i++)warm.get(mix(i+1),time(i));
  Gate g=gate(mode);long size=Size.of(g);System.err.println(pre+size);
  if(size>CAP)throw new AssertionError("initial bytes");
  long[] ids=new long[N];boolean[] paid=new boolean[N];int init=0;
  for(int i=0;i<N;i++){
   ids[i]=mix(seed+i);long t=time(i);paid[i]=g.get(ids[i],t);
   if(paid[i]){init++;if((i&127)==0&&g.get(ids[i],t))throw new AssertionError("duplicate");}
  }
  long bytes=Size.of(g);System.err.println("prefill "+init+" "+bytes);
  if(bytes>CAP)throw new AssertionError("prefill bytes");
  if(args.length>4)return;
  int waves=8;
  Hist[] all=new Hist[waves],e2e=new Hist[waves],fresh=new Hist[waves],repeat=new Hist[waves];for(int w=0;w<waves;w++){all[w]=new Hist();e2e[w]=new Hist();fresh[w]=new Hist();repeat[w]=new Hist();}
  long start=System.nanoTime()+100000000L;
  for(int w=0;w<waves;w++){
   int ng=0,rg=0,prev=0,renew=0,dups=0,early=0; long hash=0;
   for(int i=0;i<N;i++){
    long off=w*period+time(i);long target=start+off;long t=period+off;
    boolean replace=(i&3)==(w&3);
    long old=ids[i],id=replace?mix(seed+(w+1L)*N+i):old;
    long remain;
    while((remain=target-System.nanoTime())>0){
      if(remain>15000)LockSupport.parkNanos(remain-5000);else Thread.onSpinWait();
    }
    if(!grid&&paid[i]&&(i%1021)==0){early++;if(g.get(old,t-1))throw new AssertionError("early");}
    long before=System.nanoTime();boolean ok=g.get(id,t);long after=System.nanoTime();
    all[w].add(after-before);e2e[w].add(after-target);
    (replace?fresh[w]:repeat[w]).add(after-before);
    if(!replace&&paid[i]){prev++;if(ok)renew++;}
    ids[i]=id;paid[i]=ok;hash=hash*31+id;
    if(ok){if(replace)ng++;else rg++;if((i%1021)==0){dups++;if(g.get(id,t))throw new AssertionError("dup");}}
   }
   long lag=Math.max(0,System.nanoTime()-start-(w+1)*period);
   System.out.println(pre+(w+1)+","+bytes+","+init+","+ng+","+rg+","+prev+","+renew+","+all[w].pct(500)+","+all[w].pct(990)+","+all[w].pct(999)+","+fresh[w].pct(990)+","+repeat[w].pct(990)+","+e2e[w].pct(990)+","+e2e[w].max+","+lag+","+early+","+dups+","+hash);
  }
  long end=Size.of(g);if(end>CAP||end!=bytes)throw new AssertionError("end bytes "+end);
 }
}
