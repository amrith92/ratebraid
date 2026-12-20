import io.ratebraid.core.ReadyAdmission;
import java.util.*;

/** Benchmark-only additional gate. Each grant pays one quantum of credit.
 * The selector gives this owner local indexes into the authoritative key/label arrays. */
public final class Pacing {
    static final int L=2000000, B=40;
    static long quantum, balance, now, last;
    static final long[] indexes=new long[500], keys=new long[500];
    static final boolean[] verified=new boolean[500];
    static final byte[] out=new byte[500];
    static ReadyAdmission selector;
    static Scale.Gate ledger;
    static int next;
    static long check(long index,long t) {
        int i=Math.toIntExact(index);
        if(!verified[i] && balance<quantum) return 1;
        if(!ledger.take(keys[i],t)) throw new AssertionError("unexpected key denial");
        if(!verified[i]) balance-=quantum;
        return 0;
    }
    static void phase(String name,int sets,int v,int good,int bad) {
        int n=v+good+bad;
        int xv=0,xg=0,xb=0,zero=0,streak=0,maxGap=0;
        long initial=balance;
        for(int r=0;r<sets;r++){
            now+=1_000_000;
            balance+=Math.min(B*quantum-balance,now-last);
            last=now;
            for(int i=0;i<n;i++){
                indexes[i]=i;keys[i]=Scale.key(next++);verified[i]=i>=bad+good;
            }
            int accepted=selector.admit(indexes,verified,out,n,now), opened=0;
            for(int i=0;i<n;i++) if(out[i]==1){
                if(ledger.take(keys[i],now)) throw new AssertionError("unpaid grant");
                if(i<bad) {xb++;opened++;}
                else if(i<bad+good){xg++;opened++;}
                else xv++;
            }
            if(accepted>100 || balance<0) throw new AssertionError("credit");
            if(opened==0){zero++;maxGap=Math.max(maxGap,++streak);} else streak=0;
        }
        System.out.println(name+","+sets+","+v*sets+","+good*sets+","+bad*sets+","+xv+","+xg+","+xb+","
            +zero+","+maxGap+","+initial+","+balance+","+quantum);
        if(xv!=v*sets) throw new AssertionError("lost protected traffic");
    }
    public static void main(String[] args){
        Scale.configure(100000000,86400);
        ledger=Scale.build("BLOCKED");
        for(next=0;next<Scale.n;next++)
            if(!ledger.take(Scale.key(next),0)) throw new AssertionError("fill "+next);
        System.err.println("100M live");
        quantum=1+(Scale.period-1)/(L-B+1);
        balance=B*quantum;
        selector=new ReadyAdmission(Pacing::check,60,40,1_000_000,10,500,new SplittableRandom(7901));
        System.out.println("phase,sets,offeredV,offeredGood,offeredBots,grantedV,grantedGood,grantedBots,zeroOpen,maxEmptyMs,initial,remaining,quantumNs");
        phase("prefix",156250,0,0,40);
        phase("clean",10000,85,15,0);
        phase("mixed",30000,85,15,400);
        phase("anonymous",60000,0,100,400);
    }
}
