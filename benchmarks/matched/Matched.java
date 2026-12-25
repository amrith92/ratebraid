package bench;

import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.security.MessageDigest;
import java.util.*;

/** Offline replay only. Admission Bench supplies the clocks, exact controls and independent audits. */
public final class Matched {
    record Input(Workload w, byte[] knownGood, int slots, boolean local) {}
    private static final int MILLION = 1_000_000;

    private static LimitPolicy limit(String name, Limiter.Budget b) {
        return new LimitPolicy(name, b.rate(), b.burst(), 60);
    }

    private static final Set<String> CONTROLS = Set.of("exact", "dense", "bucket");

    // Match the public one-policy, 64-stripe preset for both reserve implementations.
    static int owners(int budget) {
        int count = 8;
        while ((long) count * 32768 < budget) count *= 2;
        return count;
    }

    static int arena(int budget, String engine) {
        if (CONTROLS.contains(engine)) return 0;
        if (engine.equals("shared") || engine.equals("direct")) return budget;
        int slots = budget - 3 * 64 * owners(budget) - 2048;
        if (slots < 16) throw new IllegalArgumentException("Retry reserve needs at least 3600 budget slots");
        return slots;
    }

    static Limiter open(Input data, String engine) throws Exception {
        Workload w = data.w();
        if (CONTROLS.contains(engine)) {
            return Replay.factory(engine).open(w.policy(), w.tenants(), w.accounts());
        }
        var builder = RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(3)
                .withShardCapacity(16384).withSketch(4, 4096)
                .withSegmentedExactMemory(8192, 2048, 16)
                .withStagedAdmission(1, 1000);
        int slots = arena(data.slots(), engine);
        switch (engine) {
            case "shared" -> builder.withCompactingTagIndex(slots);
            case "direct" -> builder.withCompactingTagIndex(slots, true);
            case "retry" -> builder.withRetryAwareTagIndex(slots, owners(data.slots()));
            case "optimized" -> builder.withOptimizedRetryAwareTagIndex(slots, owners(data.slots()));
            default -> throw new IllegalArgumentException("Unknown engine");
        }
        var core = builder.build();
        var service = core.bindPinned(limit("service", w.policy().service()), 1);
        var tenant = core.bind(limit("tenant", w.policy().tenant()));
        var account = core.bind(limit("account", w.policy().account()));
        var batch = core.newBatch();
        return (time, u, a) -> {
            batch.add(service, 1);
            batch.add(tenant, (u + 1L) * 0x9e3779b97f4a7c15L);
            batch.add(account, (a + 1L) * 0x9e3779b97f4a7c15L);
            return batch.checkNanos(time) == 0;
        };
    }

    static Input population() {
        int n = 2 * MILLION;
        int[] u = new int[n], a = new int[n];
        long[] t = new long[n];
        for (int i = 0; i < n; i++) {
            a[i] = i % MILLION;
            u[i] = a[i] % 128;
            t[i] = (i / MILLION) * Limiter.SECOND + a[i] * 500L;
        }
        return new Input(new Workload("million", Workload.policy(MILLION, MILLION, 10000, 10000),
                t, u, a, 128, MILLION), null, 1_156_720, false);
    }

    static void warm(Input input, String engine) throws Exception {
        var w = input.w();
        var fresh = open(input, engine);
        for (int i=0; i<Math.min(50_000,w.size()); i++) {
            fresh.admit(w.time()[i],w.tenant()[i],w.account()[i]);
        }
    }

    static void measure(Input data, String engine, int round, int position) throws Exception {
        var w = data.w();
        warm(data,engine);
        System.gc();
        int n = w.size();
        var gate = open(data,engine);
        long[] latency = new long[n];
        byte[] decisions = new byte[n];
        for(int i=0;i<n;i++) {
            long t = w.time()[i];
            int u = w.tenant()[i], a = w.account()[i];
            long start = System.nanoTime();
            boolean paid = gate.admit(t,u,a);
            latency[i] = System.nanoTime()-start;
            if (paid) decisions[i] = 1;
        }
        long bytes = Footprint.measure(gate);
        if (bytes <= 0) throw new AssertionError("Missing heap agent");
        var s = new Replay.Score(w);
        int good = 0, goodGranted = 0, goodReference = 0, goodMissed = 0;
        boolean waves = Set.of("million", "returning", "returning-sized").contains(w.name());
        long firstMissed = 0, firstGrants = 0;
        long[] granted = new long[n];
        for(int i=0;i<n;i++) {
            boolean paid = decisions[i] != 0;
            long previous = s.reference;
            if (paid) granted[(int)s.granted] = latency[i];
            s.accept(w.time()[i],w.tenant()[i],w.account()[i],paid);
            if (data.knownGood()!=null && data.knownGood()[i]==1) {
                good++;
                if (paid) goodGranted++;
                if (previous!=s.reference) {
                    goodReference++;
                    if(!paid) goodMissed++;
                }
            }
            if (waves && i+1==n/2) {
                firstMissed = s.missed;
                firstGrants = s.granted;
                if(s.reference!=n/2) throw new AssertionError("Unexpected reference count");
            }
        }
        if (s.unsafe!=0 || (CONTROLS.contains(engine) && s.missed+s.extra!=0)) {
            throw new AssertionError(engine+" failed safety or control agreement on "+w.name());
        }
        long debts = s.shadow.debts(w.time()[n-1]);
        Arrays.sort(latency);
        Arrays.sort(granted,0,(int)s.granted);
        if (waves && (s.reference != n || s.repeat > firstMissed || s.repeat > s.missed-firstMissed))
            throw new AssertionError("Invalid return counts");
        String digest = data.local() ? "" :
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(decisions));
        Object[] row = {w.name(),round,position,engine,n,w.tenants(),w.accounts(),
                arena(data.slots(), engine),s.reference,s.granted,s.matching,s.missed,
                s.extra,s.unsafe,s.eligibleDenied,s.repeat,debts,bytes,Replay.quantile(latency,.5),
                Replay.quantile(latency,.99),Replay.quantile(latency,.999),
                s.granted==0 ? "" : granted[(int)Math.ceil(s.granted*.99)-1],
                waves ? firstGrants : "",waves ? firstMissed : "",waves ? s.missed-firstMissed : "",
                data.knownGood()==null ? "" : good, data.knownGood()==null ? "" : goodGranted,
                data.knownGood()==null ? "" : goodReference,data.knownGood()==null ? "" : goodMissed,digest};
        System.out.println(String.join(",", Arrays.stream(row).map(String::valueOf).toList()));
    }

    static void run(Input data, int rounds) throws Exception {
        run(data, rounds, List.of("exact", "dense", "bucket", "shared"));
    }

    static void run(Input data, int rounds, List<String> variants) throws Exception {
        List<String> engines = new ArrayList<>(variants);
        Collections.shuffle(engines,new Random(241223));
        for (int r=1;r<=rounds;r++) {
            for(int j=0;j<engines.size();j++) measure(data,engines.get(j),r,j+1);
            Collections.rotate(engines,1);
        }
    }

    static void header() {
        System.out.println("case,round,position,engine,offers,tenants,accounts,tagSlots,reference,granted,matching,"
                +"missed,extra,unsafe,eligibleDenied,repeatRefusals,liveDebts,bytes,p50Ns,p99Ns,p999Ns,grantP99Ns,"
                +"firstGrants,firstMissed,returnMissed,knownGood,goodGranted,goodReference,goodMissed,decisionSHA256");
    }

    public static void main(String[] args) throws Exception {
        header();
        int rounds = Integer.parseInt(args[0]);
        for (String name : Arrays.copyOfRange(args,1,args.length)) {
            if (name.equals("reserve")) {
                var variants = List.of("shared", "direct", "retry", "optimized");
                run(population(), rounds, variants);
                var w = Workload.load("returning");
                run(new Input(w, null, 16384, false), rounds, variants);
                var sized = new Workload("returning-sized", w.policy(), w.time(), w.tenant(), w.account(),
                        w.tenants(), w.accounts());
                run(new Input(sized, null, 65536, false), rounds, variants);
                run(new Input(Workload.load("cluster006"), null, 16384, false), rounds, variants);
            } else if (name.equals("million")) {
                run(population(), rounds);
            } else {
                var w=Workload.load(name);
                run(new Input(w,null,16384,false),rounds);
                if (name.startsWith("cluster")) {
                    var tight=new Workload(name+"-tight",Workload.policy(500,50,1,1),
                            w.time(),w.tenant(),w.account(),w.tenants(),w.accounts());
                    run(new Input(tight,null,16384,false),rounds);
                }
            }
        }
    }
}
