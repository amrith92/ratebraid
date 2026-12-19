import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.util.Arrays;
import java.util.Locale;

/** Same workload for both engines. Read diagnostics on the sole writer
 * between intervals. No reflective access occurs in the measured loop. */
public final class RouteTrace {
    static Object field(Object instance,String name) throws Exception {
        var f=instance.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(instance);
    }
    public static void main(String[] args) throws Exception {
        boolean prior=false;
        var g=RatebraidLimiter.builder().withPackedLedger(112000,0,false).build();
        var b=g.bind(new LimitPolicy("demo",1,1,1));
        long time=0,key=0;
        System.out.println("engine,phase,second,groups,marked,refs,max_refs,live_slots,issued,admitted,retries,unsafe,overflow_writes,reuses,cpu_ns_call,p99_ns");
        var cpu=java.lang.management.ManagementFactory.getThreadMXBean();
        for(int period=0;period<4;period++) {
            int rate=period==1?192000:96000;
            int length=period==1?16:period==3?2:128;
            if (period==3) time+=6_000_000_000L;
            for (int epoch=1;epoch<=length;epoch++) {
                long[] samples=new long[rate/32];
                int n=0,ok=0,retry=0,unsafe=0;
                long start=cpu.getCurrentThreadCpuTime();
                for(int i=0;i<rate;i++,key++) {
                    long now=time+i*1_000_000_000L/rate;
                    long wait;
                    if ((i & 31)==(epoch & 31)) {
                        long t=System.nanoTime();
                        wait=b.checkNanos(key,now);
                        samples[n++]=System.nanoTime()-t;
                    } else wait=b.checkNanos(key,now);
                    if (wait==0) {
                        ok++;
                        if ((i&63)==7) {
                            retry++;
                            if (b.checkNanos(key,now)==0) unsafe++;
                        }
                    }
                }
                long nanos=cpu.getCurrentThreadCpuTime()-start;
                if (unsafe!=0) throw new AssertionError();
                Arrays.sort(samples);
                time+=1_000_000_000L;
                int groups=0,marked=0,refs=0,max=0,live=0;
                for(Object shard:(Object[])field(field(b,"ledger"),"shards")){
                    Object p=field(shard,"packed");
                    int[] words=(int[])field(p,prior?"occupied":"directory");
                    byte[] meta=(byte[])field(p,"metadata");
                    groups+=words.length;
                    for(int j=0;j<words.length;j++) {
                        int count=words[j]&0x3ffffff;
                        if(prior?meta[j]<0:count!=0) marked++;
                        live+=prior?Integer.bitCount(words[j]):words[j]>>>26;
                        if(!prior) {refs+=count;max=Math.max(count,max);}
                    }
                }
                var stats=g.storageStats("demo");
                System.out.printf(Locale.ROOT,"%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.2f,%d%n",
                    args[0],new String[]{"steady","peak","recovery","after_gap"}[period],epoch,groups,
                    marked,prior?-1:refs,prior?-1:max,live,rate,ok,retry,unsafe,stats.overflowWrites(),
                    stats.expiredReuses(),(double)nanos/(rate+retry),samples[(int)Math.ceil(.99*n)-1]);
            }
        }
    }
}
