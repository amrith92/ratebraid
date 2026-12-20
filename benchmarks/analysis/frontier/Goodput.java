import io.ratebraid.core.ReadyAdmission;
import java.util.*;
import java.lang.management.*;

/** Paired class mixes, disjoint identifiers, one shared, preloaded burst-one ledger. */
public final class Goodput {
    static final long STEP=1_000_000L;
    static final int W=4096, ROUNDS=256;
    static final long[] keys=new long[W];
    static final boolean[] verified=new boolean[W], legitimate=new boolean[W];
    static final byte[] result=new byte[W];
    static final ThreadMXBean cpu=ManagementFactory.getThreadMXBean();
    static Scale.Gate ledger;
    static int next;
    static long now;
    record Shape(String name,int bots,int open,int protectedGood,int protectedBad) {}
    static final Shape attack=new Shape("rotating",400,15,85,0);
    static final Shape[] mixes={
        new Shape("quiet",0,20,40,0), attack,
        new Shape("shift",0,5,95,0), new Shape("flood",3000,40,60,0),
        new Shape("openOnly",0,100,0,0),new Shape("anonymous",900,100,0,0),
        new Shape("compromised",0,40,60,100), new Shape("repeat",400,15,85,0),
        new Shape("indebted",400,15,85,0), new Shape("splitArrival",400,15,85,0)
    };
    static final String[] arms={"fifo","static","priorityFIFO","uniform","floor0","floor10","floor40"};
    static ReadyAdmission[] controllers;
    static long check(long k,long t){return ledger.take(k,t)?0:1;}
    static int count;
    static void append(int n,boolean trusted,boolean good,String type) {
        int id=next;
        for(int j=0;j<n;j++) {
            keys[count]=Scale.key(switch(type){
                case "repeat" -> id;
                case "indebted" -> j;
                default -> next;
            });
            next++;
            verified[count]=trusted;
            legitimate[count++]=good;
        }
    }
    static void apply(String arm,ReadyAdmission controller,int offset) {
        if(controller!=null) {
            controller.admit(keys,arm.equals("uniform")?null:verified,result,count,now);
            return;
        }
        Arrays.fill(result,0,count,(byte)0);
        boolean pooled=arm.equals("fifo");
        int p=pooled?0:60,s=pooled?100:40;
        for(int phase=0;phase<(arm.equals("priorityFIFO")?2:1);phase++) {
            for(int i=0;i<count;i++) {
                if(arm.equals("priorityFIFO") && verified[i]!=(phase==0)) continue;
                boolean priv=verified[i] && p>0;
                if(!priv && (s==0 || (verified[i] && arm.equals("static")))) continue;
                if(!ledger.take(keys[i],now)) {
                    result[i]=2;
                    continue;
                }
                if(priv) p--; else s--;
                result[i]=1;
            }
        }
    }
    static void run(Shape shape,int round,int a,String state,int fragment) {
        String arm=arms[a];
        count=0;
        if(fragment!=2) {
            append(shape.bots,false,false,shape.name);
            append(shape.open,false,true,"fresh");
        }
        if(fragment!=1) {
            append(shape.protectedBad,true,false,"fresh");
            append(shape.protectedGood,true,true,"fresh");
        }
        // For split arrivals the stateless comparison arms have already spent
        // their shared credits. The verified-only second fragment gets at most 60.
        long start=cpu.getCurrentThreadCpuTime(), wall=System.nanoTime();
        if(fragment==2 && controllers[a]==null) {
            if(arm.equals("fifo")) Arrays.fill(result,0,count,(byte)0);
            else apply("static",null,0);
        } else apply(arm,controllers[a],0);
        wall=System.nanoTime()-wall;
        long cost=cpu.getCurrentThreadCpuTime()-start;
        int ok=0,v=0,o=0,b=0,bad=0,denied=0,demand=0,unsafe=0;
        for(int i=0;i<count;i++) {
            if(legitimate[i]) demand++;
            if(result[i]==2) denied++;
            if(result[i]!=1) continue;
            ok++;
            if(legitimate[i]) {
                if(verified[i]) v++; else o++;
            } else {
                if(verified[i]) bad++; else b++;
            }
            if(ledger.take(keys[i],now)) unsafe++;
        }
        if(unsafe!=0 || ok>100 || (shape.name.equals("indebted") && b>0)
            || (shape.name.equals("repeat") && b>1)) throw new AssertionError();
        if(state.equals("spare") && !Set.of("indebted","repeat").contains(shape.name) && denied!=0)
            throw new AssertionError("unexpected coupling");
        System.out.printf(Locale.ROOT,"%s,%s,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
            state,shape.name,round,arm,fragment,count,demand,v,o,b,bad,denied,unsafe,cost,wall);
    }
    static void trial(Shape shape,int r,String state) {
        now+=STEP;
        for(int j=0;j<arms.length;j++) {
            int a=(j+r)%arms.length;
            if(shape.name.equals("splitArrival")) {
                run(shape,r,a,state,1);
                run(shape,r,a,state,2);
            } else run(shape,r,a,state,0);
        }
    }
    public static void main(String[] args) {
        int n=Integer.parseInt(args[0]);
        Scale.configure(n,86400);
        ledger=Scale.build(args[1]);
        controllers=new ReadyAdmission[arms.length];
        int[] floors={0,0,0,0,0,10,40};
        for(int a=3;a<arms.length;a++) {
            int p=a==3?0:60;
            controllers[a]=new ReadyAdmission(Goodput::check,p,100-p,STEP,floors[a],W,
                new SplittableRandom(871+a));
        }
        for(next=0;next<n;next++)
            if(!ledger.take(Scale.key(next),0)) throw new AssertionError("fill "+next);
        System.err.println("prefilled "+next);
        System.out.println("state,shape,round,arm,fragment,offered,demand,verifiedGood,openGood,openBad,verifiedBad,keyRefused,unsafe,cpuNs,wallNs");
        for(int r=0;r<ROUNDS;r++) for(Shape shape:mixes) trial(shape,r,"spare");
        int accepted=0;
        for(int i=0;i<n/16;i++) if(ledger.take(Scale.key(next++),now)) accepted++;
        System.err.println("additional pressure grants "+accepted);
        for(int r=0;r<64;r++) trial(attack,r,"pressure");
        now+=Scale.period;
        for(int r=0;r<64;r++) trial(attack,r,"recovery");
        System.err.println("complete at id "+next);
    }
}
