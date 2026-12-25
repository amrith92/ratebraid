package bench;
import java.util.*;
import java.io.*;
import java.nio.file.*;
import io.ratebraid.core.TestSalts;
import java.security.MessageDigest;
public class Controlled {
    static long runqueue() throws Exception {
        return Long.parseLong(Files.readString(Path.of("/proc/thread-self/schedstat")).trim().split(" +")[1]);
    }
    static final int N=100000;
    static void play(Workload w, Limiter gate, boolean clock, long[] start, long[] end, byte[] decisions, long base) {
        for(int i=0;i<N;i++) {
            long t=w.time()[i],due=base+t,s;
            while((s=System.nanoTime())<due) Thread.onSpinWait();
            boolean yes=clock || gate.admit(t,w.tenant()[i],w.account()[i]);
            long e=System.nanoTime();
            start[i]=s;end[i]=e;decisions[i]=(byte)(yes?1:0);
        }
    }
    public static void main(String[] argv) throws Exception {
        var self = Files.readSymbolicLink(Path.of("/proc/thread-self")).getFileName().toString();
        if (new ProcessBuilder("taskset","-pc",argv[3],self).inheritIO().start().waitFor()!=0)
            throw new AssertionError("affinity");
        var w=Workload.load(argv[4]);var dir=Path.of(argv[0]);
        boolean clock=argv[1].equals("clock");
        int reps=Integer.parseInt(argv[2]);
        var factory=Replay.factory("ratebraid-combined");
        long[] s=new long[N],e=new long[N],lat=new long[N],service=new long[N];
        byte[] decisions=new byte[N];
        try(var stats=new PrintStream(dir.resolve("times.csv").toFile());
            var events=new PrintStream(dir.resolve("events.csv").toFile())) {
            stats.println("round,offers,missed,unsafe,hash,late,call99,fromDue99,callMax,gapMax,elapsedNs,baseNs,queueWaitNs");
            events.println("round,index,kind,begin,end");
            for(int r=-5;r<=reps;r++) {
                TestSalts.reset(5000L+r);
                var warm=factory.open(w.policy(),w.tenants(),w.accounts());
                for(int i=0;i<50000;i++)warm.admit(w.time()[i],w.tenant()[i],w.account()[i]);
                var gate=factory.open(w.policy(),w.tenants(),w.accounts());
                long q1=runqueue();
                long base=r<1?0:System.nanoTime()+5_000_000;
                play(w,gate,clock,s,e,decisions,base);
                long q2=runqueue();
                if(r<1)continue;
                int late=0;
                var score=new Replay.Score(w);
                long maxGap=0;
                for(int i=0;i<N;i++) {
                    long due=base+w.time()[i],eligible=Math.max(i==0?base:e[i-1],due);
                    long gap=s[i]-eligible;
                    if(gap>=500000) events.println(r+","+i+",gap,"+eligible+","+s[i]);
                    maxGap=Math.max(maxGap,gap);
                    if (s[i]-due>100000)late++;
                    service[i]=e[i]-s[i];lat[i]=e[i]-due;
                    if(service[i]>=500000)events.println(r+","+i+",call,"+s[i]+","+e[i]);
                    score.accept(w.time()[i],w.tenant()[i],w.account()[i],decisions[i]!=0);
                }
                if(score.unsafe!=0)throw new AssertionError();
                Arrays.sort(lat);Arrays.sort(service);
                stats.println(r+","+N+","+score.missed+","+score.unsafe+","+HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(decisions))+","+late+","+service[98999]+","+lat[98999]+","+service[N-1]+","+maxGap+","+(e[N-1]-base)+","+base+","+(q2-q1));
            }
        }
    }
}
