import io.ratebraid.core.ReadyAdmission;
import java.util.*;
import java.lang.management.*;

/** Pre-existing ledger load is accounted separately from the subsequent open population. */
public final class Headroom {
    static ReadyAdmission control;
    static Scale.Gate ledger;
    static long now;
    static int next, limit;
    static void phase(String name,int frames,int v,int o) {
        long[] keys=new long[v+o], times=new long[frames];
        byte[] results=new byte[keys.length];
        boolean[] labels=new boolean[keys.length];
        Arrays.fill(labels,0,v,true);
        int verified=0,open=0,denied=0,unsafe=0;
        for(int f=0;f<frames;f++) {
            for(int i=0;i<keys.length;i++) keys[i]=Scale.key(next++);
            now+=1_000_000;
            long start=System.nanoTime();
            int ok=control.admit(keys,labels,results,keys.length,now);
            times[f]=System.nanoTime()-start;
            if(ok>100) throw new AssertionError();
            for(int i=0;i<keys.length;i++) {
                if(results[i]==2) denied++;
                if(results[i]!=1) continue;
                if(i<v) verified++; else open++;
                if(ledger.take(keys[i],now)) unsafe++;
            }
        }
        Arrays.sort(times);
        System.out.printf("%d,%s,%d,%d,%d,%d,%d,%d,%d,%d%n",limit,name,frames,v*frames,o*frames,
                verified,open,denied,unsafe,times[(int)(.99*frames)]);
        if(unsafe>0) throw new AssertionError();
    }
    public static void main(String[] args) {
        limit=Integer.parseInt(args[0]);
        Scale.configure(100000000,86400);
        ledger=Scale.build("BLOCKED");
        for(next=0;next<Scale.n;next++)
            if(!ledger.take(Scale.key(next),0)) throw new AssertionError("fill "+next);
        control=new ReadyAdmission((k,t)->ledger.take(k,t)?0:1,60,40,1_000_000,10,100,
            new SplittableRandom(765),limit<0?null:new ReadyAdmission.OpenLimit(limit,Scale.period));
        phase("attack",156250,0,40);
        phase("legitimate",10000,85,15);
        now+=65*(1+(Scale.period-1)/64);
        phase("recovered",10000,85,15);
    }
}
