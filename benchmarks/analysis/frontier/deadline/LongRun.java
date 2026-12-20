import io.ratebraid.core.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.*;

/** A single 100M prefill. Four disjoint owner populations, with same-boundary collision witnesses. */
public class LongRun {
    static final int N=100_000_000, STEP=1000, DAYS=Integer.getInteger("days",10);
    // Shift each successive period, including its fresh traffic, by the same
    // additional lag. The prefill stays at t=0..period. Preserve event order.
    static final long LAG=Long.getLong("lagNanos",0L);
    static final long GRACE=Long.getLong("graceNanos",1_000_000L);
    // Constant shift plus block jitter. Adjacent blocks remain ordered because
    // the jitter is smaller than the minimum 864 us inter-arrival gap.
    static final boolean JITTER=Boolean.getBoolean("jitter");
    static final boolean PROTECT=Boolean.getBoolean("protect");
    static final long WIDTH=500_000L;
    static long shift(int day,int begin){
        if(day==0)return 0;
        return day*WIDTH + Long.remainderUnsigned(Scale.mix(20261220L+day*(long)N+begin),WIDTH+1);
    }
    static final int[][] input=new int[4][25_100_000];
    static final int[] count=new int[4];
    static final Thread[] threads=new Thread[4];
    static final CyclicBarrier sync=new CyclicBarrier(4);
    static final Object[] stores=new Object[64];
    static Method contains;
    static OwnedAdmission ledger;
    static Object field(Object o,String name)throws Exception{
        Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(o);
    }
    static long stripe(long h){
        h=(h^(h>>>33))*0xff51afd7ed558ccdL;
        h=(h^(h>>>33))*0xc4ceb9fe1a85ec53L;
        return (h^(h>>>33))&63;
    }
    static boolean resident(long k)throws Exception{
        return (boolean)contains.invoke(stores[(int)stripe(k)],k);
    }
    static void run(int owner)throws Exception{
        int inc=count[owner], slots=Scale.slots/4, spare=slots-inc;
        int[] indexes=input[owner];
        for(int i=0;i<inc;i++){
            int id=indexes[i];
            if(ledger.checkNanos(Scale.key(id),Scale.time(id))!=0)throw new AssertionError("fill");
        }
        boolean graceOnly=Boolean.getBoolean("graceOnly");
        boolean guarded=JITTER?PROTECT:graceOnly || ((owner>=2) != Boolean.getBoolean("swap"));
        var plan=DebtPlan.sustained(spare,Scale.period);
        var policy=new SurvivalAdmission.Policy(slots,inc,new SurvivalAdmission.Lane(32,1_000_000,plan),
            new SurvivalAdmission.Lane(1,1_000_000,new DebtPlan(0,Scale.period,Scale.period)),0,100,1,1,1);
        var auth=new SurvivalAdmission.Authority(){
            public boolean verified(long k,long t){return false;}
            public boolean eligibleNewcomer(long k,long t){return false;}
        };
        ReadyAdmission.KeyGate fresh=ledger::checkNanos;
        if(guarded)fresh=JITTER?ledger.freshGateForRenewalDelay(2*WIDTH):ledger.freshGate(GRACE,graceOnly?0:1);
        var gate=new SurvivalAdmission(policy,auth,fresh,Scale.period,new SplittableRandom(owner+33));
        long[] keys=new long[100], trio=new long[3],times=new long[3],delay=new long[3];
        byte[] out=new byte[100];
        int next=N;
        sync.await();
        for(int day=1;day<=DAYS;day++){
            long minDelay=Long.MAX_VALUE,maxDelay=0;
            long base=Math.multiplyExact(day,Math.addExact(Scale.period,LAG));
            int pos=0,added=0,asked=0,denied=0,misses=0,evictions=0,witness=0,checks=0,unexplained=0;
            int min=Integer.MAX_VALUE,max=0,last=0,hour=0;
            for(int begin=0;begin<N;begin+=STEP){
                int h=(int)((long)begin*24/N);
                if(h!=hour){min=Math.min(min,added-last);max=Math.max(max,added-last);last=added;hour=h;}
                long delta=JITTER?shift(day,begin):0;
                long drift=LAG+delta-(JITTER?shift(day-1,begin):0);
                if(JITTER && (drift<0 || drift>2*WIDTH))throw new AssertionError("lag");
                minDelay=Math.min(minDelay,drift);maxDelay=Math.max(maxDelay,drift);
                long now=base+delta+Scale.time(begin);
                boolean tie=pos<inc && indexes[pos]==begin;
                long target=Scale.key(begin);
                boolean before=tie && resident(target);
                int n=0;
                for(int i=0;i<100;i++){
                    long k=Scale.key(next++);
                    if(ledger.ownerIndex(k)==owner)keys[n++]=k;
                }
                asked+=n;
                added+=gate.admit(keys,null,out,n,now);
                boolean displaced=before && !resident(target);
                if(displaced)evictions++;
                for(int j=0;j<n;j++){
                    if(out[j]==ReadyAdmission.KEY_LIMIT)denied++;
                    if(out[j]==ReadyAdmission.GRANTED && (Scale.mix(keys[j])&255)==0){
                        if(ledger.checkNanos(keys[j],now)==0)throw new AssertionError("fresh retry");
                        checks++;
                    }
                }
                while(pos<inc && indexes[pos]<begin+STEP){
                    int m=0;
                    while(m<3 && pos+m<inc && indexes[pos+m]<begin+STEP){
                        int id=indexes[pos+m];trio[m]=Scale.key(id);times[m]=base+delta+Scale.time(id);m++;
                    }
                    if(m==3)ledger.checkThreeNanos(trio,times,delay,0);
                    else for(int j=0;j<m;j++)delay[j]=ledger.checkNanos(trio[j],times[j]);
                    for(int j=0;j<m;j++){
                        int id=indexes[pos+j];
                        if(delay[j]>0){
                            misses++;
                            if(id==begin && displaced)witness++;
                            else unexplained++;
                            System.err.printf("day=%d owner=%d id=%d offset=%d displaced=%b retryNs=%d%n",
                                day,owner,id,id-begin,id==begin && displaced,delay[j]);
                        }else if((id&255)==0){
                            if(ledger.checkNanos(trio[j],times[m-1])==0)throw new AssertionError("renewal retry");
                            checks++;
                        }
                    }
                    pos+=m;
                }
            }
            if(JITTER)System.err.printf("owner=%d day=%d minDelayNs=%d maxDelayNs=%d%n",owner,day,minDelay,maxDelay);
            min=Math.min(min,added-last);max=Math.max(max,added-last);
            int live=gate.state(Math.addExact(base, Scale.period)+(JITTER?day*WIDTH:0)).ordinary().live();
            if(live>spare||added>spare||pos!=inc||witness+unexplained!=misses)throw new AssertionError();
            System.out.printf("%d,%d,%b,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",day,owner,guarded,
                inc,spare,asked,added,denied,live,min,max,misses,evictions,witness,unexplained,checks);
            sync.await();
        }
    }
    public static void main(String[] args)throws Exception{
        Scale.configure(N,86400);
        if(JITTER && (System.getProperty("graceNanos")!=null || LAG!=0 || Boolean.getBoolean("graceOnly")
                || Boolean.getBoolean("swap") || Scale.period/N<=WIDTH))throw new IllegalArgumentException("jitter mode");
        if(PROTECT&&!JITTER)throw new IllegalArgumentException("protect requires jitter");
        if(JITTER)System.err.printf("jitter=true protect=%b inclusiveNs=%d held=0%n",PROTECT,2*WIDTH);
        if(LAG<0 || LAG>Scale.period/100 || GRACE<0 || DAYS<1 || DAYS>100)
            throw new IllegalArgumentException("invalid replay parameters");
        if(!JITTER)System.err.printf("days=%d lagNs=%d graceNs=%d graceOnly=%b swap=%b%n",
                DAYS,LAG,GRACE,Boolean.getBoolean("graceOnly"),Boolean.getBoolean("swap"));
        for(int i=0;i<4;i++){
            int id=i;threads[i]=new Thread(()->{try{run(id);}catch(Throwable e){e.printStackTrace();System.exit(1);}});
        }
        ledger=new OwnedAdmission(Scale.policy,Scale.slots,OwnedAdmission.Layout.BLOCKED,threads);
        Object[] shards=(Object[])field(ledger,"shards");
        for(int i=0;i<64;i++){
            stores[i]=field(shards[i],"packed");
            long[] salts=(long[])field(stores[i],"salts");
            var r=new SplittableRandom(7000+i%2+2*(i/4));
            Arrays.setAll(salts,j->r.nextLong());
        }
        contains=stores[0].getClass().getDeclaredMethod("contains",long.class);contains.setAccessible(true);
        for(int i=0;i<N;i++){
            long k=Scale.key(i);int owner=ledger.ownerIndex(k);
            if(owner!=(stripe(k)&3))throw new AssertionError();
            input[owner][count[owner]++]=i;
        }
        System.out.println("day,owner,guarded,incumbents,spare,offered,added,denied,live,minHour,maxHour,miss,evicted,witness,other,retries");
        for(Thread t:threads)t.start();
        for(Thread t:threads)t.join();
    }
}
