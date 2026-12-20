import io.ratebraid.core.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

// One paced selector feeds four independent owners. Each phase drains
// completely. Synthetic request time is separate from scheduling time.
public final class Ingress extends Affinity {
    static final int stagedWidth=Integer.getInteger("stagedWidth",0);
    static final String mode=System.getProperty("threeIngress","default");
    static int drainReady(int id,Receiver r){
        if(mode.equals("three"))return queue.drainThree(id,64,r);
        if(mode.equals("scalar"))return queue.drain(id,64,r);
        return stagedWidth==0 ? queue.drain(id,64,r,8) : queue.drainStaged(id,64,r,stagedWidth);
    }
    static final int M=1_000_000;
    static final int[] rates={0,250000,1000000,4000000,250000};
    static final CyclicBarrier phases=new CyclicBarrier(W+1);
    static final AtomicReference<Throwable> failure=new AtomicReference<>();
    static OwnerDispatch queue;
    static volatile boolean sent;
    static long[] begin=new long[M], done=new long[M];
    static int[] seen=new int[M];
    static class Receiver implements OwnerDispatch.Handler {
        public void execute(long request,long key){
            if(request<0)throw new AssertionError("unpaid probe");
            int i=(int)request;
            done[i]=System.nanoTime(); seen[i]++;
        }
        long blocked;
        public void denied(long request,long key,long retry){
            if(retry<=0)throw new AssertionError();
            if(request<0){blocked++;return;}
            int i=(int)request;
            done[i]=System.nanoTime();seen[i]--;
        }
    }
    static final Receiver[] receivers=new Receiver[W];
    static void barrier()throws Exception{
        phases.await(300,TimeUnit.SECONDS);
        if(failure.get()!=null)throw new AssertionError(failure.get());
    }
    static void process(int id)throws Exception {
        for(int tick=0;tick<N/STEP;tick++){
            sync.await(120,TimeUnit.SECONDS);
            long t=Cycle.when(tick*STEP,PERIOD,N);
            for(int j=tick*STEP;j<(tick+1)*STEP;j++){
                long k=Frontier.key(j);
                if(owned.ownerIndex(k)==id && owned.checkNanos(k,t)!=0)throw new AssertionError("fill");
            }
            if(id==0 && tick%1000==999)System.err.println((tick+1)*STEP+" primed");
        }
        var r=receivers[id]=new Receiver();
        for(int rate:rates){
            barrier();
            while(!sent){
                if(drainReady(id,r)==0)Thread.onSpinWait();
            }
            while(drainReady(id,r)>0){}
            barrier();
        }
    }
    static String pct(long[] a,int count) {
        Arrays.sort(a,0,count);
        return a[count/2]+","+a[(int)Math.ceil(count*.99)-1]+","+a[(int)Math.ceil(count*.999)-1];
    }
    public static void main(String[] args)throws Exception {
        for(int i=0;i<W;i++){
            int id=i;threads[i]=new Thread(()->{
                try{process(id);}catch(Throwable t){failure.compareAndSet(null,t);phases.reset();sync.reset();t.printStackTrace();}});
            threads[i].setDaemon(true);
        }
        init(args[0]);
        queue=new OwnerDispatch(owned,Thread.currentThread(),256);
        for(Thread t:threads)t.start();
        long[] latency=new long[M],scheduled=new long[M];
        System.out.println("stage,rate,fresh,dispatched,backpressure,allowed,refused,blocked,probe_drops,unsafe,wall_ns,p50,p99,p999,scheduled50,scheduled99,scheduled999");
        for(int stage=0;stage<rates.length;stage++){
            sent=false;
            int rate=rates[stage],step=rate==0?0:1000000000/rate;
            Arrays.fill(seen,0); Arrays.fill(done,0);
            barrier();
            int count=0,probes=0;
            long start=System.nanoTime();
            for(int i=0;i<M;i++){
                long k=Frontier.key(N+stage*M+i);
                long t=Cycle.when(N+stage*M+i,PERIOD,N);
                if(rate!=0)while(System.nanoTime()-start<(long)i*step)Thread.onSpinWait();
                begin[i]=System.nanoTime();
                if(queue.offer(i,k,t))count++;
                else begin[i]=0;
                if((i&63)==0 && queue.offer(-1,Frontier.key(N-1-i),t))probes++;
            }
            sent=true;
            barrier();
            long wall=System.nanoTime()-start;
            int n=0,allowed=0;
            for(int i=0;i<M;i++){
                if(begin[i]==0){
                    if(done[i]!=0)throw new AssertionError("spurious");
                }else{
                    if(Math.abs(seen[i])!=1 || done[i]<begin[i])throw new AssertionError("delivery");
                    if(seen[i]>0)allowed++;
                    latency[n]=done[i]-begin[i];
                    scheduled[n++]=done[i]-start-(long)i*step;
                }
            }
            long negatives=0;for(var r:receivers){negatives+=r.blocked;r.blocked=0;}
            if(n!=count || probes!=negatives)throw new AssertionError();
            System.out.println(stage+","+rate+","+M+","+n+","+(M-n)+","+allowed+","+(n-allowed)+","+probes+","+(M/64-probes)+",0,"+wall+","+pct(latency,n)+","+pct(scheduled,n));
        }
        for(Thread t:threads)t.join();
    }
}
