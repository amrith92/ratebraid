import io.ratebraid.core.*;
import java.util.*;
import java.util.concurrent.*;

/** Simulated monotonic time. Reserve the entire incumbent population in the margin. */
public final class RenewalTrial {
    static final int N=Integer.getInteger("n",100_000_000), OWNERS=4, STEP=1000;
    static final int DAYS=3;
    static final boolean steady=Boolean.parseBoolean(System.getProperty("steady","true"));
    static final Thread[] threads=new Thread[OWNERS];
    static final CyclicBarrier sync=new CyclicBarrier(OWNERS);
    static OwnedAdmission ledger;
    static void run(int owner) throws Exception {
        long[] keys=new long[100];
        byte[] result=new byte[100];
        int inc=0;
        for(int i=0;i<N;i++){
            long k=Scale.key(i);
            if(ledger.ownerIndex(k)!=owner)continue;
            if(ledger.checkNanos(k,Scale.time(i))!=0)throw new AssertionError("prefill");
            inc++;
        }
        sync.await();
        System.err.printf("owner %d opening %d%n",owner,inc);
        int slots=Scale.slots/OWNERS, spare=slots-inc;
        var plan=steady?DebtPlan.sustained(spare,Scale.period):new DebtPlan(spare,Scale.period,71_000_000_000L);
        var policy=new SurvivalAdmission.Policy(slots,inc,new SurvivalAdmission.Lane(32,1_000_000,plan),
            new SurvivalAdmission.Lane(1,1_000_000,new DebtPlan(0,Scale.period,Scale.period)),
            0,100,1,1,1);
        var auth=new SurvivalAdmission.Authority(){
            public boolean verified(long k,long t){return false;}
            public boolean eligibleNewcomer(long k,long t){return false;}
        };
        int held=Integer.getInteger("held",-1);
        ReadyAdmission.KeyGate keysForFresh=held<0?ledger::checkNanos:ledger.freshGate(1_000_000,held);
        var gate=new SurvivalAdmission(policy,auth,keysForFresh,Scale.period,new SplittableRandom(owner+33));
        int next=N;
        for(int day=1;day<=DAYS;day++){
            int offered=0,added=0,renewed=0,denied=0,checks=0,min=Integer.MAX_VALUE,max=0,hour=0,last=0;
            for(int start=0;start<N;start+=STEP){
                long now=day*Scale.period+Scale.time(start);
                int h=(int)((long)start*24/N);
                if(h!=hour){
                    min=Math.min(min,added-last);max=Math.max(max,added-last);last=added;hour=h;
                }
                int size=0;
                for(int j=0;j<100;j++){
                    long k=Scale.key(next++);
                    if(ledger.ownerIndex(k)==owner)keys[size++]=k;
                }
                offered+=size;
                added+=gate.admit(keys,null,result,size,now);
                for(int j=0;j<size;j++){
                    if(result[j]==ReadyAdmission.KEY_LIMIT)denied++;
                    if(result[j]==ReadyAdmission.GRANTED && (Scale.mix(keys[j])&255)==0){
                        if(ledger.checkNanos(keys[j],now)==0)throw new AssertionError("fresh retry");
                        checks++;
                    }
                }
                for(int i=start;i<start+STEP;i++){
                    long k=Scale.key(i);
                    if(ledger.ownerIndex(k)!=owner)continue;
                    long t=day*Scale.period+Scale.time(i);
                    if(ledger.checkNanos(k,t)==0){
                        renewed++;
                        if((i&255)==0){
                            if(ledger.checkNanos(k,t)==0)throw new AssertionError("renew retry");
                            checks++;
                        }
                    }
                }
            }
            min=Math.min(min,added-last);max=Math.max(max,added-last);
            int live=gate.state((day+1)*Scale.period).ordinary().live();
            if(live>spare||added>spare||next!=N+day*N/10)throw new AssertionError("inventory");
            System.out.printf(Locale.ROOT,"%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                steady,owner,day,inc,spare,renewed,offered,added,denied,live,min,max,checks);
            sync.await();
        }
    }
    public static void main(String[] args)throws Exception{
        if(N%STEP!=0 || N%OWNERS!=0)throw new IllegalArgumentException();
        Scale.configure(N,86400);
        System.out.println("steady,owner,day,incumbents,spare,renewed,offered,added,placementDenied,live,minHour,maxHour,retryChecks");
        for(int i=0;i<OWNERS;i++){
            final int id=i;
            threads[i]=new Thread(()->{try{run(id);}catch(Throwable t){t.printStackTrace();System.exit(1);}});
        }
        ledger=new OwnedAdmission(Scale.policy,Scale.slots,OwnedAdmission.Layout.BLOCKED,threads);
        for(Thread t:threads)t.start();
        for(Thread t:threads)t.join();
    }
}
