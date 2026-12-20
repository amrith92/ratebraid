import io.ratebraid.core.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.concurrent.*;

// Three separately populated ledgers, identical pre-routed inputs. Compare
// every retry outside timed loops. Sample the same fresh IDs on all arms.
public final class StageMatch extends Affinity {
    static final String[] names={"scalar","window","staged"};
    static final OwnedAdmission[] arms=new OwnedAdmission[3];
    static final int width=Integer.getInteger("width",8);
    static final int seed=Integer.getInteger("seed",4);
    static final class Calls implements OwnerDispatch.Handler {
        long sample=-1, start, granted, blocked, cpu;
        int n;
        long[] times=new long[N/W/64];
        public void execute(long id,long key){
            if(id<0)throw new AssertionError("forbidden grant");
            if(id==sample)times[n++]=System.nanoTime()-start;
            granted++;
        }
        public void denied(long id,long key,long delay){
            if(id>=0 || delay<=0)throw new AssertionError("wrong denial");
            blocked++;
        }
    }
    static Calls[] runOwner(int owner)throws Exception {
        var clock=ManagementFactory.getThreadMXBean();
        Calls[] stats={new Calls(),new Calls(),new Calls()};
        long[] key=new long[STEP*2], id=key.clone(), t=key.clone();
        long[][] result={key.clone(),key.clone(),key.clone()};
        long[] keys=new long[width],times=keys.clone(),ids=keys.clone(),out=keys.clone();
        for(int tick=0;tick<2*N/STEP;tick++) {
            sync.await(120,TimeUnit.SECONDS);
            int first=tick*STEP,count=0;
            long now=Cycle.when(first,PERIOD,N);
            boolean test=first>=N;
            for(int j=first;j<first+STEP;j++) {
                long k=Frontier.key(j);
                if(route(k)==owner){
                    key[count]=k;t[count]=now;id[count++]=j;
                    if(test && (j&31)==3){key[count]=k;t[count]=now;id[count++]=-1;}
                }
                if(test && (j&127)==20 && j<2*N-STEP){
                    long old=Frontier.key(j-N+STEP);
                    if(route(old)==owner){key[count]=old;t[count]=now;id[count++]=-1;}
                }
            }
            for(int pass=0;pass<3;pass++){
                int arm=(tick+seed+pass)%3;
                var gate=arms[arm]; Calls cb=stats[arm];
                int size=arm==0?1:width, sample=(tick*31+owner*17)&127;
                long[] delays=result[arm];
                long begin=clock.getCurrentThreadCpuTime();
                for(int i=0;i<count;i+=size){
                    int n=Math.min(size,count-i);
                    cb.sample=-1;
                    if(test && sample<i+n){
                        if(id[sample]>=0){cb.sample=id[sample];cb.start=System.nanoTime();}
                        sample+=128;
                    }
                    if(arm==0){
                        long wait=gate.dispatchNanos(key[i],t[i],id[i],cb);
                        if(wait!=0)cb.denied(id[i],key[i],wait);
                        delays[i]=wait;
                    }else{
                        System.arraycopy(key,i,keys,0,n);
                        System.arraycopy(t,i,times,0,n);
                        System.arraycopy(id,i,ids,0,n);
                        if(arm==1)gate.dispatchWindowNanos(keys,times,ids,out,n,cb);
                        else gate.dispatchStagedNanos(keys,times,ids,out,n,cb);
                        System.arraycopy(out,0,delays,i,n);
                    }
                }
                if(test)cb.cpu+=clock.getCurrentThreadCpuTime()-begin;
            }
            for(int arm=1;arm<3;arm++){
                if(!Arrays.equals(result[0],0,count,result[arm],0,count))throw new AssertionError("retry drift "+tick);
            }
            if(owner==0 && tick%1000==999)System.err.println((tick+1)+" ticks");
        }
        return stats;
    }
    public static void main(String[] args)throws Exception{
        var tasks=new ArrayList<FutureTask<Calls[]>>();
        for(int o=0;o<W;o++){
            int p=o;
            var task=new FutureTask<Calls[]>(()->runOwner(p));
            threads[o]=new Thread(task); tasks.add(task);
        }
        for(int i=0;i<3;i++){init("WORDS");arms[i]=owned;}
        Frontier.seed=seed;
        for(Thread th:threads)th.start();
        for(var task:tasks)task.get();
        System.out.println("mode,width,live,admitted,blocked,unsafe,cpu_ns_call,samples,p50_ns,p99_ns,p999_ns");
        for(int i=0;i<3;i++){
            long granted=0,blocked=0,cpu=0;int n=0;
            long[] lat=new long[N/64];
            for(var task:tasks){
                Calls cb=task.get()[i];
                granted+=cb.granted;blocked+=cb.blocked;cpu+=cb.cpu;
                System.arraycopy(cb.times,0,lat,n,cb.n);n+=cb.n;
            }
            if(granted!=2*N || blocked!=3906172 || n<700000)throw new AssertionError();
            Arrays.sort(lat,0,n);
            System.out.println(names[i]+","+(i==0?1:width)+","+N+","+(granted-N)+","+blocked+",0,"+
                (double)cpu/(N+blocked)+","+n+","+lat[n/2]+","+lat[(int)Math.ceil(.99*n)-1]+","+lat[(int)Math.ceil(.999*n)-1]);
        }
    }
}
