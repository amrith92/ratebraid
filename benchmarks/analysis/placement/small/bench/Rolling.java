import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicIntegerArray;

public final class Rolling {
    static final int HOT = 4096;
    static final int NORMAL = 24000;
    static final long SECOND = 1_000_000_000L;
    record Result(int accepted, int unsafe, int returned, int repeats) {}
    public static void main(String[] args) throws Exception {
        int slots = Integer.parseInt(args[0]), workers = Integer.parseInt(args[1]);
        boolean pressure = Boolean.parseBoolean(args[2]);
        var gate = args.length == 3 ? RatebraidLimiter.builder().withExactLedger(slots).withSketch(4, 2048).build()
                : RatebraidLimiter.builder().withPackedLedger(slots,Integer.parseInt(args[3]),Boolean.parseBoolean(args[4])).build();
        var b = gate.bind(new LimitPolicy("customer", 1, 1, 60));
        var pool = Executors.newFixedThreadPool(workers);
        try {
            System.out.println("slots,workers,overload,period,new_offers,new_ok,return_offers,return_ok,blocked,unsafe,exact_reuses,spill_writes,elapsed_ns");
            long base = 100000;
            for (int epoch=0; epoch<16; epoch++) {
                int fresh = pressure && epoch>=5 && epoch<9 ? 2*NORMAL : NORMAL;
                int accepted=0,unsafe=0,returned=0,repeats=0;
                long start = System.nanoTime();
                for (int phase=0;phase<4;phase++) {
                    final long now = SECOND*epoch + phase*(SECOND/4);
                    final long offset=base;
                    final boolean first=phase==0;
                    var hits=new AtomicIntegerArray(HOT);
                    var tasks=new ArrayList<Callable<Result>>();
                    for(int w=0;w<workers;w++){
                        int worker=w;
                        tasks.add(()->{
                            int allow=0,over=0,ret=0,attempt=0;
                            for(int i=worker;i<fresh;i+=workers){
                                long k=Frontier.key((int)offset+i);
                                if(b.checkNanos(k,now)==0){
                                    allow++;attempt++;
                                    if(b.checkNanos(k,now)==0)over++;
                                }
                            }
                            if(first)for(int j=0;j<HOT;j++){
                                int k=(j+17*worker)%HOT;
                                if(b.checkNanos(Frontier.key(k),now)==0){
                                    if(hits.incrementAndGet(k)==1)ret++;else over++;
                                }
                            }
                            return new Result(allow,over,ret,attempt);
                        });
                    }
                    for(var f:pool.invokeAll(tasks)){
                        Result r=f.get();accepted+=r.accepted;unsafe+=r.unsafe;
                        returned+=r.returned;repeats+=r.repeats;
                    }
                    base+=fresh;
                }
                long time=System.nanoTime()-start;
                var stats=gate.storageStats("customer");
                System.out.printf("%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",slots,workers,pressure,epoch,
                    4*fresh,accepted,HOT,returned,repeats,unsafe,stats.expiredReuses(),stats.overflowWrites(),time);
                if(unsafe!=0)throw new AssertionError("unsafe admission");
            }
        } finally {pool.shutdownNow();}
    }
}
