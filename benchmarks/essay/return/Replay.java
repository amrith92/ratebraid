import io.ratebraid.core.Trace;
import java.util.Arrays;

public class Replay {
    public static void main(String[] args) throws Exception {
        int n = Integer.parseInt(args[0]);
        Study.seed = 331;
        Tag gate = new Tag(Tag.slots(n), Tag.width(n), 2000000);
        boolean[] live = new boolean[n], firstMiss = new boolean[n];
        System.out.println("rolling,saltSeed,n,pass,denied,tag,bank,both,other,firstStillDenied,previousLost,early,immediate,spills,full,pool,bytes");
        for(int pass = 0; pass < Integer.parseInt(args[1]); pass++) {
            int[] reasons = new int[4];
            int still = 0, lost = 0, early = 0, dup = 0;
            Trace.spills = Trace.full = Trace.pool = 0;
            for(int base = 0; base < n; base += Study.GROUP) {
                long now = Study.time(base) + pass * Study.PERIOD;
                int end = Math.min(base + Study.GROUP, n);
                for(int i = base; i < end; i += 64) if(live[i]) {
                    if(gate.get(Study.key(i), now - 1)) throw new AssertionError("early");
                    early++;
                }
                for(int i = base; i < end; i++) {
                    long k = Study.key(i);
                    Trace.reason = 0;
                    boolean ok = gate.get(k, now);
                    if(!ok) {
                        reasons[Trace.reason]++;
                        if(pass == 0) firstMiss[i] = true;
                        if(firstMiss[i]) still++;
                        if(live[i]) lost++;
                    } else if((i & 63) == 0) {
                        if(gate.get(k, now)) throw new AssertionError("duplicate");
                        dup++;
                    }
                    live[i] = ok;
                }
            }
            System.out.printf("%b,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                Trace.ROLL, System.getProperty("saltSeed"), n, pass, Arrays.stream(reasons).sum(),
                reasons[1], reasons[2], reasons[3], reasons[0], still, lost, early, dup,
                Trace.spills, Trace.full, Trace.pool, Size.of(gate));
        }
    }
}
