/** Off-grid cohort. Every phase ends with exactly N outstanding grants.
 * Fresh make-up requests have separate counters and are never timed as winners.
 * The external oracle stores one input ordinal per winner outside the gate.
 */
public final class Full {
    public static void main(String[] args) throws Exception {
        int n = Integer.parseInt(args[0]);
        Study.seed = 333;
        long cap;
        int slots;
        switch (n) {
            case 1_000_000 -> { slots = 1_143_920; cap = 9_888_872; }
            case 10_000_000 -> { slots = 11_800_048; cap = 99_881_064; }
            case 100_000_000 -> { slots = 114_223_024; cap = 962_125_416; }
            default -> throw new IllegalArgumentException();
        }
        Study.warm("compact");
        Tag gate = new Tag(slots, Tag.width(n), 2_000_000);
        long initial = Size.of(gate);
        if (initial > cap) throw new AssertionError(initial);
        System.err.println("initial=" + initial + " slots=" + slots);
        int[] winner = new int[n];
        int next = 2 * n;
        for (int phase = 0; phase < 3; phase++) {
            Study.Hist all = new Study.Hist(), yes = new Study.Hist();
            int late = 0, early = 0, duplicate = 0, pending = 0, extra = 0, debtCount = 0;
            long start = System.nanoTime();
            for (int i = 0; i < n; i++) {
                long now = Study.PERIOD * phase + 137 + 500L * i;
                if (phase > 0 && (i & 63) == 0) {
                    early++;
                    if (gate.get(Study.key(winner[i]), now - 1)) throw new AssertionError("early " + i);
                }
                int id = phase == 1 ? winner[i] : phase == 0 ? i : i + n;
                long key = Study.key(id);
                long before = System.nanoTime();
                boolean granted = gate.get(key, now);
                long elapsed = System.nanoTime() - before;
                all.add(elapsed);
                if (granted) {
                    yes.add(elapsed);
                    if (i >= 9L * n / 10) late++;
                }
                while (!granted) {
                    if (++extra > n / 100) throw new AssertionError("over 1% additional offers");
                    id = next++;
                    key = Study.key(id);
                    granted = gate.get(key, now);
                }
                winner[i] = id;
                debtCount++;
                if ((i & 63) == 0) {
                    duplicate++;
                    if (gate.get(key, now)) throw new AssertionError("duplicate " + i);
                    if (phase > 0 && i + 1 < n) {
                        pending++;
                        if (gate.get(Study.key(winner[i + 1]), now)) throw new AssertionError("lost " + i);
                    }
                }
                if ((i + 1) % 10_000_000 == 0) {
                    System.err.println("phase=" + phase + " filled=" + debtCount + " scored=" + yes.n
                            + " elapsed=" + (System.nanoTime() - start) / 1e9);
                }
            }
            long wall = System.nanoTime() - start;
            long bytes = Size.of(gate);
            if (bytes > cap || debtCount != n || (n - 1) * 500L >= Study.PERIOD) {
                throw new AssertionError(bytes);
            }
            System.out.println("individual," + n + "," + Study.seed + "," + cap + "," + phase + "," + bytes
                    + "," + all.fmt() + "," + yes.fmt() + "," + (n - yes.n) + "," + late + "," + duplicate
                    + "," + early + "," + (phase == 1 ? n : 0) + "," + (phase == 1 ? yes.n : 0)
                    + "," + wall + "," + pending + "," + extra + "," + debtCount);
        }
    }
}
