import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
public class Probe extends Frontier {
    static void composite(){
        int attempts=1000000,capacity=100000;
        for(boolean atomic:new boolean[]{true,false}){
            var gate=RatebraidLimiter.builder().build();
            var route=gate.bindPinned(new LimitPolicy("route",1,capacity,1),5);
            var source=gate.bindPinned(new LimitPolicy("src",1,1,1),6);
            var batch=gate.newBatch();
            if(source.checkNanos(6,0)!=0)throw new AssertionError();
            for(int i=0;i<attempts;i++){
                if(atomic){
                    batch.add(route,5);batch.add(source,6);
                    if(batch.checkNanos(0)==0)throw new AssertionError();
                }else if(route.checkNanos(5,0)==0 && source.checkNanos(6,0)==0)throw new AssertionError();
            }
            int remaining=0;while(route.checkNanos(5,0)==0)remaining++;
            System.out.println((atomic?"batch":"sequential")+","+attempts+","+capacity+","+remaining);
            if(remaining!=(atomic?capacity:0))throw new AssertionError();
        }
    }
    public static void main(String[] args){
        if(args.length==0){composite();return;}
        method=args[0];seed=Integer.parseInt(args[1]);n=100000;depth=4;hot=method.equals("packed")?106000:method.equals("hybrid")?112000:65536;
        interval=3600000000000L;burst=1;
        width=switch(method){case "packed"->Integer.getInteger("ticks",0);case "hybrid"->2000;case "exact"->125000;case "sketch"->60000;case "lru"->20000;default->20000;};
        var bean=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        long id=Thread.currentThread().getId();
        long[] lat=new long[31250];int k=0,accepted=0;
        long nanos=0,bytes=0;
        for(int round=-3;round<10;round++){
            var gate=keep=make();
            long before=bean.getThreadAllocatedBytes(id),cpu=bean.getCurrentThreadCpuTime();
            for(int i=0;i<n;i++){
                long x=key(i+(round+3)*n);
                boolean a;
                if(round>=0&&(i&31)==13){
                    long now=System.nanoTime();a=gate.allow(x,0);lat[k++]=System.nanoTime()-now;
                }else a=gate.allow(x,0);
                if(a&&round>=0)accepted++;
            }
            if(round>=0){
                nanos+=bean.getCurrentThreadCpuTime()-cpu;
                bytes+=bean.getThreadAllocatedBytes(id)-before;
            }
        }
        Arrays.sort(lat);
        System.out.println(method+","+seed+","+accepted+","+nanos/1e6+","+bytes/1e6+","+k+","+lat[k/2]+","+lat[(int)(.99*k)]+","+lat[(int)(.999*k)]);
    }
}
