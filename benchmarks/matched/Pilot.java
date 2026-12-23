package bench;

import java.io.*;
import java.nio.file.*;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** Local only. Accept dense, de-identified integers and suppress per-request hashes. */
public final class Pilot {
    private static IllegalArgumentException invalid(int line) {
        return new IllegalArgumentException("Invalid pilot row " + line + ". Check the header, clock, IDs and label.");
    }

    static Matched.Input read(Path file, Limiter.Policy policy, int slots) throws IOException {
        long[] t = new long[4096];
        int[] u = new int[t.length], a = new int[t.length];
        byte[] good = new byte[t.length];
        int n = 0;
        BitSet tenants = new BitSet(), accounts = new BitSet();
        boolean labelled = false;
        try (BufferedReader in = Files.newBufferedReader(file)) {
            if (!"timeNs,tenant,account,knownGood".equals(in.readLine())) throw invalid(1);
            for (String row; (row = in.readLine()) != null; n++) {
                String[] fields = row.split(",", -1);
                if (fields.length != 4) throw invalid(n+2);
                if (n == t.length) {
                    t = Arrays.copyOf(t, Math.multiplyExact(n,2));
                    a = Arrays.copyOf(a,t.length);
                    u = Arrays.copyOf(u,t.length);
                    good = Arrays.copyOf(good,t.length);
                }
                try {
                    t[n] = Long.parseLong(fields[0]);
                    u[n] = Integer.parseInt(fields[1]);
                    a[n] = Integer.parseInt(fields[2]);
                } catch (NumberFormatException ignored) {
                    throw invalid(n+2);
                }
                if (t[n]<0 || t[n]>Long.MAX_VALUE-1_000_000_000_000_000L ||
                        (n>0 && t[n]<t[n-1]) || (n==0 && t[n]!=0) ||
                        u[n]<0 || a[n]<0 || u[n]>n || a[n]>n) throw invalid(n+2);
                if (u[n] > tenants.length() || a[n] > accounts.length()) throw invalid(n+2);
                tenants.set(u[n]);
                accounts.set(a[n]);
                good[n] = switch (fields[3]) {
                    case "1" -> 1;
                    case "0" -> 0;
                    case "" -> -1;
                    default -> throw invalid(n+2);
                };
                if (good[n]>=0) labelled=true;
            }
        }
        if (n==0) throw new IllegalArgumentException("Empty pilot");
        var w = new Workload("local",policy,Arrays.copyOf(t,n),Arrays.copyOf(u,n),Arrays.copyOf(a,n),
                tenants.length(),accounts.length());
        return new Matched.Input(w,labelled ? Arrays.copyOf(good,n) : null,slots,true);
    }

    public static void main(String[] args) throws Exception {
        if (args.length!=8 && args.length!=9) throw new IllegalArgumentException(
                "Expected CSV serviceRate serviceBurst tenantRate tenantBurst accountRate slotBudget rounds [shared|retry|optimized]");
        String engine = args.length==9 ? args[8] : "shared";
        if (!List.of("shared", "retry", "optimized").contains(engine))
            throw new IllegalArgumentException("Expected shared, retry or optimized");
        int[] v = Arrays.stream(args,1,8).mapToInt(Integer::parseInt).toArray();
        if (v[5]<16 || v[5]%16!=0 || v[5]>536870912 || v[6]<1) throw new IllegalArgumentException("Invalid slots or rounds");
        Matched.arena(v[5], engine);
        var policy = new Limiter.Policy(new Limiter.Budget(v[0],v[1]),new Limiter.Budget(v[2],v[3]),
                new Limiter.Budget(v[4],1));
        var input = read(Path.of(args[0]),policy,v[5]);
        Matched.header();
        Matched.run(input, v[6], List.of("exact", "dense", "bucket", engine));
    }
}
