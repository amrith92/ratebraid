import java.io.*;
import java.nio.file.*;
import java.util.*;
import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import io.github.bucket4j.*;
import com.github.benmanes.caffeine.cache.*;

public class Resident {
    interface Lim {boolean allow(long k,long t);}
    static io.ratebraid.core.OwnedAdmission ledger;
    static long events;
    static final io.ratebraid.core.OwnedAdmission.Handler action=(id,k)->events++;
    static int n, burst, depth, width, hot, seed;
    static long interval;
    static String method, shape;
    static volatile Lim keep;
    static long mix(long x){
        x=(x^(x>>>30))*0xbf58476d1ce4e5b9L;
        x=(x^(x>>>27))*0x94d049bb133111ebL;
        return x^(x>>>31);
    }
    static long key(int i){return mix(0x9e3779b97f4a7c15L*seed+i);}
    static final class Exact implements Lim {
        final long[] keys=new long[width],next=new long[width];
        public boolean allow(long k,long t){
            int j=(int)Long.remainderUnsigned(k,width);
            while(next[j]!=0 && keys[j]!=k) if(++j==width)j=0;
            long a=Math.max(t,next[j]);
            if(a-t>(burst-1)*interval)return false;
            keys[j]=k;next[j]=a+interval;return true;
        }
    }
    // Refuse new identities after 80% occupancy. Clear only after a
    // globally observed silent period sufficient for full refill.
    static final class Capped implements Lim {
        final long[] keys=new long[width],next=new long[width];
        int size;
        long last=0;
        public boolean allow(long k,long t){
            if(t-last>=interval*burst){Arrays.fill(next,0);size=0;}
            last=t;
            int j=(int)Long.remainderUnsigned(k,width);
            while(next[j]!=0 && keys[j]!=k) if(++j==width)j=0;
            if(next[j]==0){
                if(size>=width*4L/5)return false;
                size++;keys[j]=k;
            }
            long a=Math.max(t,next[j]);
            if(a-t>(burst-1)*interval)return false;
            next[j]=a+interval;return true;
        }
    }
    static final class Lru extends LinkedHashMap<Long,Long> implements Lim{
        Lru(){super(width,0.75f,true);}
        protected boolean removeEldestEntry(Map.Entry<Long,Long> e){return size()>width;}
        public boolean allow(long k,long t){
            long a=Math.max(t,getOrDefault(k,0L));
            if(a-t>(burst-1)*interval)return false;
            put(k,a+interval);return true;
        }
    }
    // Conservative debt-only comparator. Cells hold absolute next times in ns.
    static final class Sketch implements Lim{
        final long[][] cells=new long[depth][width];
        final int[] addrs=new int[depth];
        public boolean allow(long k,long t){
            long a=Long.MAX_VALUE;
            for(int j=0;j<depth;j++){
                int p=(int)Long.remainderUnsigned(mix(k+0x9e3779b97f4a7c15L*(j+1)),width);
                addrs[j]=p;a=Math.min(a,cells[j][p]);
            }
            a=Math.max(a,t);if(a-t>(burst-1)*interval)return false;
            for(int j=0;j<depth;j++)cells[j][addrs[j]]=Math.max(a+interval,cells[j][addrs[j]]);
            return true;
        }
    }
    static final class BC implements Lim, TimeMeter {
        long now;
        final Cache<Long,Bucket> cache=Caffeine.newBuilder().ticker(this::currentTimeNanos)
            .expireAfterAccess(java.time.Duration.ofNanos(burst*interval)).executor(Runnable::run).build();
        public long currentTimeNanos(){return now;}
        public boolean isWallClockBased(){return false;}
        public boolean allow(long k,long t){
            now=t;
            return cache.get(k, ignored->Bucket.builder().withCustomTimePrecision(this)
                .addLimit(b->b.capacity(burst).refillGreedy(1,java.time.Duration.ofNanos(interval)))
                .build()).tryConsume(1);
        }
    }
    static RatebraidLimiter engine;
    static Lim make(){
        switch(method){
            case "aligned":
                var own=new io.ratebraid.core.OwnedAdmission(new LimitPolicy("test",1e9/interval,burst,1),hot,io.ratebraid.core.OwnedAdmission.Layout.valueOf(System.getProperty("layout","PRIMARY")),Thread.currentThread());
                ledger=own;
                var rng=new Random(92843);
                try {
                    for(Object stripe:(Object[])RouteTrace.field(own,"shards")){
                        long[] salts=(long[])RouteTrace.field(RouteTrace.field(stripe,"packed"),"salts");
                        for(int j=0;j<salts.length;j++)salts[j]=rng.nextLong();
                    }
                }catch(Exception ex){ throw new RuntimeException(ex); }
                return (k,t)->own.dispatchNanos(k,t,k,action)==0;
            case "packed":
                engine=RatebraidLimiter.builder().withPackedLedger(hot,width,depth!=0).build();
                var dense=engine.bind(new LimitPolicy("test",1e9/interval,burst,1));
                return (k,t)->dense.checkNanos(k,t)==0;
            case "hybrid":
                engine=RatebraidLimiter.builder().withExactLedger(hot).withSketch(depth,width).build();
                var selected=engine.bind(new LimitPolicy("test",1e9/interval,burst,1));
                return (k,t)->selected.checkNanos(k,t)==0;
            case "fixed":
                var fixed=RatebraidLimiter.builder().withConservationLedger().withShardCapacity(hot).withSketch(depth,width).build();
                var f=fixed.bind(new LimitPolicy("test",1e9/interval,burst,1));
                return (k,t)->f.checkNanos(k,t)==0;
            case "rb":
                var limiter=RatebraidLimiter.builder().withShardCapacity(hot).withSketch(depth,width).build();
                var budget=limiter.bind(new LimitPolicy("test",1e9/interval,burst,1));
                return (k,t)->budget.checkNanos(k,t)==0;
            case "exact":return new Exact();
            case "capped":return new Capped();
            case "lru":return new Lru();
            case "sketch":return new Sketch();
            case "bc":return new BC();
            default:throw new IllegalArgumentException();
        }
    }
    static long used(){System.gc();System.gc();var r=Runtime.getRuntime();return r.totalMemory()-r.freeMemory();}
    static long peak()throws IOException{return Long.parseLong(Files.readString(Path.of("/proc/self/status")).split("VmHWM:")[1].trim().split("\\s+")[0])*1024;}
    static int cost(int i){return burst==1?1:(i%16==0?burst:1);}
    static String header="method,shape,n,seed,period_s,depth,width,hot,offers,first_ok,primary_ok,primary_total,live,partial_retry,partial_ok,blocked_retry,unsafe,recovered,recovery_ok,total_bytes,hwm_bytes,run_ns,samples,p50_ns,p99_ns,p999_ns";
    static int count;
    static long[] samples;
    static boolean call(Lim gate,long k,long t,int i){
        if((i&1023)!=((i>>>10)&1023))return gate.allow(k,t);
        long start=System.nanoTime();boolean ok=gate.allow(k,t);samples[count++]=System.nanoTime()-start;return ok;
    }
    static long quant(double p){return samples[(int)Math.ceil(p*count)-1];}
    public static void main(String[] args)throws Exception{
        method=args[0];shape=args[1];n=Integer.parseInt(args[2]);seed=Integer.parseInt(args[3]);
        interval=Long.parseLong(args[4])*1000000000L;
        depth=Integer.parseInt(args[5]);width=Integer.parseInt(args[6]);hot=Integer.parseInt(args[7]);
        burst=shape.startsWith("mixed")?3:1;
        boolean fill=shape.endsWith("fill");
        int cap=fill?2*n:n;
        int saveWidth=width,saveHot=hot;
        if(!method.equals("packed"))width=16384;hot=1024;
        hot=1048576; Lim warm=make();
        for(int i=0;i<150000;i++)warm.allow(key(i%10000),i);
        warm=null; engine=null; width=saveWidth;hot=saveHot;
        byte[] debit=new byte[cap];
        samples=new long[cap/1024+2];
        var pool=java.lang.management.ManagementFactory.getPlatformMXBeans(java.lang.management.BufferPoolMXBean.class).stream().filter(x->x.getName().equals("direct")).findFirst().orElseThrow();
        long base=used(),nativeBase=pool.getMemoryUsed();
        Lim gate=keep=make();
        int live=0,ok=0,total=0,offers=0;
        long started=System.nanoTime();
        for(int i=0;i<cap && live<n;i++){
            long k=key(i),t=(long)(interval*0.5*((double)i/n));
            int b=cost(i);
            int accepted=call(gate,k,t,i)?1:0;
            for(int j=1;j<b;j++)if(gate.allow(k,t))accepted++;
            debit[i]=(byte)accepted;
            if(accepted>0)live++;
            total+=b;ok+=accepted;offers++;
            if(offers%10000000==0)System.err.println(offers+" offered "+live+" live");
        }
        long elapsed=System.nanoTime()-started;
        if(gate instanceof BC c)c.cache.cleanUp();
        long heap=used()-base,off=pool.getMemoryUsed()-nativeBase,retained=heap+off;
        System.err.println("heap "+heap+", direct "+off);
        if(engine!=null)System.err.println("primary "+engine.storageStats("test"));
        Arrays.sort(samples,0,count);
        // Distinct sampled keys, old and new, before any refill. Record legality against actual accepts.
        if (live!=n) throw new AssertionError();
        int partial=0,partialOk=0,blocked=0,unsafe=0;
        int stride=offers>=1000000?97:7;
        for(int i=seed%stride;i<offers;i+=stride){
            boolean retry=gate.allow(key(i),fill?interval-1:interval*3/4);
            if(debit[i]==burst){blocked++;if(retry)unsafe++;}
            else {partial++;if(retry)partialOk++;}
        }
        try(var out=new PrintWriter("resident-"+System.getProperty("layout")+".csv")){
            out.println("shape,requests,callbacks,unsafe,cpu_ns_call,p50,p99,p999");
            var clock=java.lang.management.ManagementFactory.getThreadMXBean();
            for(int mode=0;mode<5;mode++){
                int size=4000000;
                long[] stats=new long[size/32];
                long before=events;
                long a=clock.getCurrentThreadCpuTime();
                for(int i=0;i<size;i++){
                    int x=(int)Long.remainderUnsigned(mix(i+13),n);
                    int id=switch(mode){
                        case 0 -> x;
                        case 1 -> i%10==0 ? x : x&4095;
                        case 2 -> x&4095;
                        case 3 -> 1234;
                        default -> i;
                    };
                    long k=key(id);
                    long time=mode<4?interval*3/4:Affinity.PERIOD+(long)(interval*0.5*((double)i/n));
                    boolean sample=(i&31)==((i>>>5)&31);
                    long start=sample?System.nanoTime():0;
                    long wait=ledger.dispatchNanos(k,time,i,action);
                    if(sample)stats[i/32]=System.nanoTime()-start;
                    if(mode<4){
                        long expected=Affinity.PERIOD+(long)(interval*0.5*((double)id/n))-time;
                        if(wait!=expected)throw new AssertionError(wait+" != "+expected);
                    }else if(wait!=0)throw new AssertionError(wait);
                }
                long cpu=clock.getCurrentThreadCpuTime()-a;
                if(events-before!=(mode==4?size:0))throw new AssertionError();
                Arrays.sort(stats);
                int l=stats.length;
                out.println(new String[]{"uniform","90pct","hot4096","one","renew"}[mode]+","+size+","+(events-before)+",0,"+(double)cpu/size+","+stats[l/2]+","+stats[l*99/100-1]+","+stats[l*999/1000-1]);
            }
        }
        int rec=0,recOk=0;
        for(int i=seed%stride;i<offers;i+=stride){
            rec++;if(gate.allow(key(i),(burst+2)*interval))recOk++;
        }
        if((method.equals("exact")||method.equals("bc")) && (ok!=total||partial!=partialOk||unsafe!=0||recOk!=rec))throw new AssertionError();
        if(!method.equals("lru")&&unsafe!=0)throw new AssertionError("unsafe "+unsafe);
        if(engine!=null)System.err.println("final "+engine.storageStats("test"));
        if(fill&&live!=n)throw new AssertionError("did not reach live target");
        System.out.println(header);
        System.out.println(String.join(",",method,shape,""+n,""+seed,""+(interval/1000000000),""+depth,""+width,""+hot,""+offers,""+live,""+ok,""+total,""+live,""+partial,""+partialOk,""+blocked,""+unsafe,""+rec,""+recOk,""+retained,""+peak(),""+elapsed,""+count,""+quant(.5),""+quant(.99),""+quant(.999)));
        java.lang.ref.Reference.reachabilityFence(debit);
    }
}
