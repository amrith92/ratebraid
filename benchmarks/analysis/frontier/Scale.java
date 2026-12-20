import com.github.benmanes.caffeine.cache.*;
import io.github.bucket4j.*;
import io.ratebraid.core.*;
import io.ratebraid.core.policy.LimitPolicy;
import java.lang.management.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** One process per cell. One owner. All times use the configured integer refill rate. */
public final class Scale {
    interface Gate { boolean take(long key, long now); }
    static long mix(long x) {
        x=(x^(x>>>30))*0xbf58476d1ce4e5b9L;
        x=(x^(x>>>27))*0x94d049bb133111ebL;
        return x^(x>>>31);
    }
    static long key(int i) { return mix(0x9e3779b97f4a7c15L+i); }
    static int n, slots;
    static long period;
    static LimitPolicy policy;
    static void configure(int size, int seconds) {
        n=size;
        slots=n*21/20;
        policy=new LimitPolicy("frontier",1.0/seconds,1,seconds);
        long rate=new java.math.BigDecimal(policy.limitPerSecond()).movePointRight(9).longValue();
        period=1+999_999_999_999_999_999L/rate;
    }
    static long time(int i) { return i*(period/n)+i*(period%n)/n; }

    // Independent primitive oracle for burst-one grants. Slots are a time-ordered ring.
    // Dead copies can coexist. Unlink by exact slot, never by key.
    static final class Ring implements Gate {
        final long[] keys=new long[slots], due=new long[slots];
        final int[] head=new int[slots/2], next=new int[slots];
        int cursor;
        int bucket(long k) { return (int)(((k & 0xffffffffL)*head.length)>>>32); }
        public boolean take(long k,long t) {
            int h=bucket(k);
            for(int i=head[h]-1;i>=0;i=next[i]-1)
                if(keys[i]==k && due[i]>t) return false;
            int j=cursor;
            if(due[j]>t) return false;
            if(due[j]!=0) {
                int b=bucket(keys[j]),i=head[b]-1;
                if(i==j) head[b]=next[j];
                else {
                    while(next[i]!=j+1) i=next[i]-1;
                    next[i]=next[j];
                }
            }
            keys[j]=k;
            due[j]=t+period;
            next[j]=head[h];
            head[h]=j+1;
            cursor=(j+1==slots)?0:j+1;
            return true;
        }
    }

    static final class MapGate implements Gate {
        final Map<Long,Long> map=new ConcurrentHashMap<>(slots);
        final long[] ring=new long[slots];
        int cursor, size;
        public boolean take(long k,long t) {
            Long d=map.get(k);
            if(d!=null && d>t) return false;
            if(size==slots) {
                Long old=map.get(ring[cursor]);
                if(old>t) return false;
                map.remove(ring[cursor]);
            } else size++;
            // Benchmark trace never renews an expired key before its slot is reclaimed.
            ring[cursor]=k;
            cursor=(cursor+1==slots)?0:cursor+1;
            map.put(k,t+period);
            return true;
        }
    }
    static final class BucketCache implements Gate, TimeMeter {
        long now;
        final Cache<Long,Bucket> cache=Caffeine.newBuilder().ticker(this::currentTimeNanos)
            .expireAfterAccess(Duration.ofNanos(period)).executor(Runnable::run).build();
        public long currentTimeNanos(){return now;}
        public boolean isWallClockBased(){return false;}
        public boolean take(long k,long t) {
            now=t;
            return cache.get(k,ignored->Bucket.builder().withCustomTimePrecision(this)
                .addLimit(b->b.capacity(1).refillGreedy(1,Duration.ofNanos(period)))
                .build()).tryConsume(1);
        }
    }
    static final class Sketch implements Gate {
        final long[][] due;
        Sketch(double bytes) { due=new long[4][(int)(n*bytes/32)]; }
        int index(long k,int d) {
            return (int)(((mix(k+0x9e3779b97f4a7c15L*d)&0xffffffffL)*due[d].length)>>>32);
        }
        public boolean take(long k,long t) {
            int a=index(k,0), b=index(k,1), c=index(k,2), d=index(k,3);
            if(due[0][a]>t && due[1][b]>t && due[2][c]>t && due[3][d]>t) return false;
            due[0][a]=due[1][b]=due[2][c]=due[3][d]=t+period;
            return true;
        }
    }
    static Gate build(String name) {
        switch(name) {
            case "ring": return new Ring();
            case "map": return new MapGate();
            case "bucket": return new BucketCache();
            case "lru":
                var lru=new LinkedHashMap<Long,Long>(16,.75f,true) {
                    protected boolean removeEldestEntry(Map.Entry<Long,Long> e){return size()>n/2;}
                };
                return (k,t)->{
                    Long due=lru.get(k);
                    if(due!=null && due>t) return false;
                    lru.put(k,t+period);
                    return true;
                };
            case "packed":
                var p=RatebraidLimiter.builder().withPackedLedger(slots,0,false).build().bind(policy);
                return (k,t)->p.checkNanos(k,t)==0;
            case "BLOCKED": case "WORDS":
                var o=new OwnedAdmission(policy,slots,OwnedAdmission.Layout.valueOf(name),Thread.currentThread());
                return (k,t)->o.checkNanos(k,t)==0;
            default: return new Sketch(Double.parseDouble(name.substring("sketch".length())));
        }
    }
    static final BufferPoolMXBean direct=ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)
        .stream().filter(b->"direct".equals(b.getName())).findFirst().orElseThrow();
    static final ThreadMXBean cpu=ManagementFactory.getThreadMXBean();
    static long used() {
        System.gc(); System.gc();
        return Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory()+direct.getMemoryUsed();
    }
    static volatile Gate gate;
    static boolean[] live;
    static long bytes;
    static String id;
    static void phase(String name,int count,int start,long at,boolean probe,boolean skew) {
        Gate g=gate;
        long[] latency=new long[1+(count>>7)];
        var random=new SplittableRandom(763);
        int grants=0, tries=0, samples=0;
        double log=Math.log(n);
        long c=cpu.getCurrentThreadCpuTime(), wall=System.nanoTime();
        for(int j=0;j<count;j++) {
            int i=probe?(skew?(int)Math.exp(log*random.nextDouble()):random.nextInt(name.equals("retry")?count:n)):j;
            if(probe && !live[i]) continue;
            long k=key(start+i), t=at<0?time(start+i):at;
            boolean sample=(tries++ & 127)==0;
            long before=sample?System.nanoTime():0;
            boolean ok=g.take(k,t);
            if(sample) latency[samples++]=System.nanoTime()-before;
            if(ok) grants++;
            if(!probe && i<n) live[i]=ok;
        }
        wall=System.nanoTime()-wall;
        c=cpu.getCurrentThreadCpuTime()-c;
        if(name.equals("fill")) bytes=used()-bytes;
        Arrays.sort(latency,0,samples);
        System.out.printf(Locale.ROOT,"%s,%d,%s,%d,%d,%d,%d,%.2f,%.2f,%d,%d%n",
            id,bytes,name,tries,grants,probe?0:tries-grants,probe?grants:0,
            wall/(double)tries,c/(double)tries,latency[(int)(samples*.99)],samples);
    }
    public static void main(String[] args) {
        int sec=Integer.parseInt(args[2]);
        configure(Integer.parseInt(args[1]),sec);
        int rotate=Math.min(n,Integer.parseInt(args[3]));
        id=args[0]+","+n+","+sec+","+period;
        live=new boolean[n];
        bytes=used();
        gate=build(args[0]);
        phase("fill",n,0,-1,false,false);
        phase("uniform",1000000,0,period-1,true,false);
        phase("logRank",1000000,0,period-1,true,true);
        phase("rotate",rotate,n,-1,false,false);
        phase("pressure",n/5,2*n,time(n+rotate-1),false,false);
        phase("retry",n/5,2*n,time(n+rotate-1),true,false);
    }
}
