import java.util.Arrays;

/** Original 4 ms batches. Scored offers keep their original names even after refusal. */
class Study {

    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
    static long seed;

    static long key(int i) {
        return mix(seed + i);
    }

    static class Hist {
        long[] bins = new long[110000];
        long n;
        long worst;
        long sum;

        void add(long dt) {
            n++;
            bins[(int)(dt < 100000 ? dt : Math.min(109999, 100000 + (dt - 100000) / 1000))]++;
            worst = Math.max(worst, dt);
            sum += dt;
        }

        int pct(int q) {
            long left = (n * q + 999) / 1000;
            for (int i = 0; i < bins.length; i++) if ((left -= bins[i]) <= 0) return i < 100000 ? i : 100000 + (i - 100000) * 1000;
            throw new Error();
        }

        String fmt() {
            return n + "," + pct(500) + "," + pct(990) + "," + pct(999) + "," + worst + "," + Arrays.stream(bins, 100000, bins.length).sum();
        }
    }
    static final long STEP = 4000000L;
    static final long PERIOD = 64000000000L;
    static final int GROUP = 8000;

    static long time(int i) {
        return (long)(i / GROUP) * STEP;
    }

    static Gate make(String mode, int n, long cap) throws Exception {
        return new Tag(Tag.slots(n), Tag.width(n), 2000000);
    }

    static void warm(String mode) throws Exception {
        Gate g = make(mode, 1000000, 10000000);
        for (int i = 0; i < 500000; i++) {
            long k = key(i);
            g.get(k, time(i));
            if ((i & 31) == 0) g.get(k, time(i));
        }
    }

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        int n = Integer.parseInt(args[1]);
        seed = Long.parseLong(args[2]);
        long cap = Long.parseLong(args[3]);
        String pre = mode + "," + n + "," + seed + "," + cap + ",";
        warm(mode);
        Gate g = make(mode, n, cap);
        boolean[] live = new boolean[n];
        long bytes = Size.of(g);
        if (bytes > cap) throw new Error("cap " + bytes);
        System.err.println(pre + "initial=" + bytes + " slots=" + Tag.slots(n));
        for (int phase = 0; phase < 3; phase++) {
            Hist all = new Hist();
            Hist yes = new Hist();
            Hist no = new Hist();
            long late = 0;
            long dup = 0;
            long early = 0;
            long unexpired = 0;
            long prev = 0;
            long again = 0;
            long start = System.nanoTime();
            for (int base = 0; base < n; base += GROUP) {
                long now = time(base) + phase * PERIOD;
                int stop = Math.min(n, base + GROUP);
                if (phase > 0) {
                    for (int i = base; i < stop; i += 64) {
                        if (live[i]) {
                            early++;
                            if (g.get(key(i), now - 1)) throw new Error("premature " + i);
                        }
                    }
                }
                for (int i = base; i < stop; i++) {
                    long k = key(phase == 2 ? i + n : i);
                    long t0 = System.nanoTime();
                    boolean ok = g.get(k, now);
                    long dt = System.nanoTime() - t0;
                    all.add(dt);
                    (ok ? yes : no).add(dt);
                    if (phase == 1 && live[i]) {
                        prev++;
                        if (ok) again++;
                    }
                    if (phase == 2 && (i & 63) == 0 && i + GROUP < n && live[i + GROUP]) {
                        unexpired++;
                        if (g.get(key(i + GROUP), now)) throw new Error("lost live key " + i);
                    }
                    if (ok) {
                        if (i >= 9L * n / 10) late++;
                        if ((i & 63) == 0) {
                            dup++;
                            if (g.get(k, now)) throw new Error("duplicate " + i);
                        }
                    }
                    live[i] = ok;
                }
                if (stop % 10000000 == 0) System.err.println(pre + "phase=" + phase + " i=" + stop + " served=" + yes.n + " elapsed=" + (System.nanoTime() - start) / 1.0E9);
            }
            long wall = System.nanoTime() - start;
            long end = Size.of(g);
            if (end > cap) throw new Error("graph " + end);
            System.out.println(pre + phase + "," + end + "," + all.fmt() + "," + yes.fmt() + "," + no.n + "," + late + "," + dup + "," + early + "," + prev + "," + again + "," + wall + "," + unexpired);
            if (phase == 2) {
                // Additional offers are outside the scored sample.
                long total = yes.n;
                int j = n;
                while (total < n && j < n + n / 100) {
                    if (g.get(key(n + j++), 2 * PERIOD + time(n - 1))) total++;
                }
                if (Size.of(g) > cap || total != n) throw new Error("top up incomplete " + total);
                System.err.println(pre + "simultaneous=" + total + " extras=" + (j - n) + " size=" + Size.of(g));
            }
        }
    }
}
