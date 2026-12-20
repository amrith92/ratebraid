import io.ratebraid.core.ReadyAdmission;
import java.util.*;

/** Counts successful fresh principal grants, on top of a real daily ledger.
 * An authenticated session lookup is modeled, never performed here. */
public final class Quality {
    static final int[] points={0,1,4,10,20,40,60,70,71,80,90,100,120,160,200,240,280,320,339,340,341,360,380,400};
    static final int rounds=256;
    static final long[] keys=new long[500];
    static final boolean[] verified=new boolean[500], good=new boolean[500];
    static final byte[] out=new byte[500];
    static Scale.Gate ledger;
    static int next;
    static long now;
    static final String[] names={"current","shuffle","endpoint","blind"};

    // Complete verification must already have occurred outside this simulation.
    // Authentication evidence comes from the server. No caller flag participates.
    record Session(long subject, int issuer, int audience, long expires, boolean revoked, boolean bound) {}
    static boolean trusted(Session session,long principal,long time) {
        return session!=null && session.subject==principal && session.issuer==17 && session.audience==51
            && session.expires>time && !session.revoked && session.bound;
    }
    static void classifierTests() {
        long id=123;
        if(!trusted(new Session(id,17,51,2,false,true),id,1) || trusted(null,id,1)) throw new AssertionError();
        for(Session s:new Session[]{new Session(124,17,51,2,false,true),new Session(id,18,51,2,false,true),
            new Session(id,17,50,2,false,true),new Session(id,17,51,1,false,true),
            new Session(id,17,51,2,true,true),new Session(id,17,51,2,false,false)})
            if(trusted(s,id,1)) throw new AssertionError("bad evidence");
    }

    static void realization(int m,int run,int arm,ReadyAdmission control,SplittableRandom rng) {
        for(int i=0;i<500;i++) {
            keys[i]=Scale.key(next++);
            // All attackers first. Verified attackers have genuine compromised authorizations.
            good[i]=i>=400;
            boolean valid=i<m || (i>=400 && i<485);
            verified[i]=trusted(valid?new Session(keys[i],17,51,now+1,false,true):null,keys[i],now);
        }
        if(arm==1 || arm==2) {
            for(int i=499;i>0;i--) {
                int j=rng.nextInt(i+1);
                long k=keys[j]; keys[j]=keys[i]; keys[i]=k;
                boolean b=good[j]; good[j]=good[i]; good[i]=b;
                b=verified[j];verified[j]=verified[i];verified[i]=b;
            }
        }
        int ok=control.admit(keys,arm==3?null:verified,out,500,now);
        int v=0,o=0,vg=0,og=0;
        for(int i=0;i<500;i++) {
            if(out[i]==2) throw new AssertionError("key coupling");
            if(out[i]!=1) continue;
            if(ledger.take(keys[i],now)) throw new AssertionError("early retry");
            if(verified[i]) {v++;if(good[i])vg++;}
            else {o++;if(good[i])og++;}
        }
        if(ok!=100 || ok!=v+o) throw new AssertionError("service total");
        System.out.println(m+","+run+","+names[arm]+","+v+","+o+","+vg+","+og);
    }
    public static void main(String[] args) {
        classifierTests();
        Scale.configure(100000000,86400);
        ledger=Scale.build("BLOCKED");
        for(next=0;next<Scale.n;next++)
            if(!ledger.take(Scale.key(next),0)) throw new AssertionError("fill "+next);
        System.err.println("100M live, evidence tests passed");
        System.out.println("m,run,arm,v,o,vg,og");
        for(int m:points) {
            var controls=new ReadyAdmission[4];
            for(int a=0;a<4;a++) {
                int p=a==3?0:60, floor=a==2 && m>340?40:10;
                controls[a]=new ReadyAdmission((k,t)->ledger.take(k,t)?0:1,p,100-p,1000000,floor,500,
                    new SplittableRandom(90210L+17*m+a));
            }
            var rng=new SplittableRandom(m+477L);
            for(int r=0;r<rounds;r++) {
                now+=1000000;
                for(int j=0;j<4;j++){
                    int a=(r+j)%4;
                    realization(m,r,a,controls[a],rng);
                }
            }
        }
        System.err.println("passed "+(points.length*rounds*4)+" sets, "+(next-Scale.n)+" fresh keys");
    }
}
