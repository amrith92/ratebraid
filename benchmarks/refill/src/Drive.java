package io.ratebraid.core;
import static java.lang.System.nanoTime;

import java.io.*;
import java.util.*;

class Drive {
    static class Child {
        Process p;
        DataInputStream rd;
        DataOutputStream wr;
        int listen;
        Child(int i, String port, String dir) throws Exception {
            p = new ProcessBuilder("java", "-Xms256m", "-Xmx512m", "-XX:ActiveProcessorCount=2", "-cp",
                    System.getProperty("java.class.path"), Node.class.getName(), "" + i, port, dir)
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
            rd = new DataInputStream(new BufferedInputStream(p.getInputStream()));
            wr = new DataOutputStream(new BufferedOutputStream(p.getOutputStream()));
            listen = rd.readInt();
            long delta = nanoTime() - rd.readLong();
            if (delta < 0 || delta > 500000000L)
                throw new AssertionError("clock");
        }
        void expect(int i) throws Exception {
            if (rd.readInt() != i)
                throw new AssertionError();
        }
    }
    record Case(String mode, String profile, int period) {}
    static final boolean PARTIAL = "1".equals(System.getenv("PARTIAL"));
    static int ep;
    public static void main(String[] args) throws Exception {
        String dir = args[1];
        int forks = Integer.parseInt(args[2]), n = Integer.parseInt(args[3]),
            epochBase = Integer.parseInt(args[4]);
        Child[] arr = {new Child(0, args[0], dir), new Child(1, args[0], dir)};
        for (int i = 0; i < 2; i++) {
            arr[i].wr.writeInt(arr[1 - i].listen);
            arr[i].wr.flush();
        }
        var modes = PARTIAL ? List.of("pooled", "static", "each", "batch4")
                            : List.of("pooled", "reclaim", "assist");
        try (var f = new PrintWriter(dir + "/cases.csv")) {
            f.println("epoch,fork,profile,mode,period_us,waves,elapsed_ns");
            for (int run = 0; run <= forks; run++) {
                List<Case> cases = new ArrayList<>();
                for (String mode : modes) {
                    if (run == 0) {
                        cases.add(new Case(mode, "overload", 3000));
                        cases.add(new Case(mode, "skew", 3500));
                        continue;
                    }
                    if (PARTIAL) {
                        for (String p : List.of("skewload", "step", "vary", "randomload", "flip", "overload"))
                            cases.add(new Case(mode, p, 2000));
                        continue;
                    }
                    for (String p : List.of("step", "reverse", "flip", "overload", "skewload", "random",
                                 "randomload", "vary"))
                        cases.add(new Case(mode, p, 5000));
                    for (String p : List.of("skewload", "random")) cases.add(new Case(mode, p, 1500));
                }
                Collections.shuffle(cases, new Random(run + 98454 + epochBase));
                for (Case trial : cases) {
                    int waves = run == 0 ? 70 : Math.min(n, trial.profile.startsWith("random") ? 240 : 200);
                    int epoch = epochBase + (++ep);
                    for (var c : arr) {
                        var d = c.wr;
                        d.writeInt(epoch);
                        d.writeUTF(trial.mode);
                        d.writeUTF(trial.profile);
                        d.writeInt(waves);
                        d.writeInt(run + epochBase / 1000);
                        d.flush();
                    }
                    for (var c : arr) c.expect(1);
                    long start = nanoTime() + 3000000;
                    for (int w = 0; w < waves; w++) {
                        for (int k = 0; k < 2; k++) {
                            var c = arr[(w + k + epoch) % 2];
                            c.wr.writeLong(start + w * 1000L * trial.period);
                            c.wr.flush();
                        }
                        for (var c : arr) c.expect(w);
                    }
                    long end = nanoTime();
                    for (var c : arr) c.expect(2);
                    f.printf("%d,%d,%s,%s,%d,%d,%d%n", epoch, run, trial.profile, trial.mode, trial.period,
                            waves, end - start);
                    f.flush();
                }
            }
        } finally {
            for (var c : arr) {
                c.wr.writeInt(-1);
                c.wr.flush();
            }
            for (var c : arr)
                if (c.p.waitFor() != 0)
                    throw new IOException();
        }
    }
}
