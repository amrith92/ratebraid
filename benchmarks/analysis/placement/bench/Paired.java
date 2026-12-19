import io.ratebraid.core.*;
import java.util.*;
import java.util.concurrent.*;
import java.lang.management.ManagementFactory;

// Both full ledgers are live. Swap service order each tick after routing the input once.
public class Paired extends Affinity {
    static final OwnedAdmission[] ledgers=new OwnedAdmission[2];
    static final class Stat implements OwnedAdmission.Handler {
        long cpu,grants,blocked,refused;
        int n;
        long[] samples=new long[N/W/64];
        public void execute(long id,long key) { grants++; }
    }
    static Stat[] process(int worker) throws Exception {
        var clock=ManagementFactory.getThreadMXBean();
        Stat[] stats={new Stat(),new Stat()};
        long[] key=new long[2*STEP];
        int[] req=new int[key.length];
        for(int tick=0;tick<2*N/STEP;tick++){
            sync.await(90,TimeUnit.SECONDS);
            int first=tick*STEP, n=0;
            long now=Cycle.when(first,PERIOD,N);
            boolean test=first>=N;
            for(int j=first;j<first+STEP;j++){
                long k=Frontier.key(j);
                if(route(k)==worker){
                    key[n]=k; req[n++]=j;
                    if(test && (j&31)==3){key[n]=k;req[n++]=-1;}
                }
                if(test && (j&127)==20 && j<2*N-STEP){
                    long old=Frontier.key(j-N+STEP);
                    if(route(old)==worker){key[n]=old;req[n++]=-1;}
                }
            }
            for(int pass=0;pass<2;pass++){
                int index=(tick+pass)&1;
                Stat s=stats[index];
                var ledger=ledgers[index];
                long start=clock.getCurrentThreadCpuTime();
                for(int i=0;i<n;i++){
                    int id=req[i];
                    boolean sample=test && id>=0 && (id&127)==(tick&127);
                    long a=sample?System.nanoTime():0;
                    long delay=ledger.dispatchNanos(key[i],now,id,s);
                    if(sample)s.samples[s.n++]=System.nanoTime()-a;
                    if(id<0){
                        if(delay<=0)throw new AssertionError("unpaid");
                        s.blocked++;
                    }else if(delay!=0) {
                        if(!test)throw new AssertionError("fill");
                        s.refused++;
                    }
                }
                if(test)s.cpu+=clock.getCurrentThreadCpuTime()-start;
            }
            if(worker==0 && tick%1000==999)System.err.println((tick+1)+" ticks");
        }
        return stats;
    }
    public static void main(String[] args)throws Exception {
        var tasks=new ArrayList<FutureTask<Stat[]>>();
        for(int i=0;i<W;i++){
            int id=i;
            var task=new FutureTask<Stat[]>(()->process(id));
            threads[i]=new Thread(task);tasks.add(task);
        }
        init("PRIMARY");ledgers[0]=owned;
        init("FIXED");ledgers[1]=owned;
        for(Thread t:threads)t.start();
        System.out.println("layout,live_start,offered,admitted,forbidden,unsafe,cpu_ns_call,samples,p50_ns,p99_ns,p999_ns");
        for(int arm=0;arm<2;arm++){
            long[] times=new long[N/64];
            int n=0;
            long ok=0,refused=0,cpu=0,blocked=0;
            for(var f:tasks){
                Stat s=f.get()[arm];
                System.arraycopy(s.samples,0,times,n,s.n);n+=s.n;
                ok+=s.grants;refused+=s.refused;cpu+=s.cpu;blocked+=s.blocked;
            }
            if(ok+refused!=2*N || blocked!=3906172)throw new AssertionError();
            Arrays.sort(times,0,n);
            System.out.println((arm==0?"PRIMARY":"FIXED")+","+N+","+N+","+(ok-N)+","+blocked+",0,"+(double)cpu/(N+blocked)+","+n+","+times[n/2]+","+times[(int)Math.ceil(n*.99)-1]+","+times[(int)Math.ceil(n*.999)-1]);
        }
    }
}
