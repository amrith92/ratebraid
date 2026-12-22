package io.ratebraid.core;

import java.lang.reflect.Field;
import java.util.Random;

/** Check representation transitions directly. All times in nano-permits. */
public final class LocalEpochTest {
    private static void require(boolean property) {
        if (!property) {
            throw new AssertionError();
        }
    }

    private static void budget() throws Exception {
        int[][] inputs = {{1156720, 1142384, 64}, {11813824, 11713472, 512},
            {114237664, 113449184, 4096}};
        for (int[] row : inputs) {
            var builder = RatebraidLimiter.builder().withOptimizedRetryAwareTagIndex(row[0]);
            Field tags = builder.getClass().getDeclaredField("fineSlots");
            Field side = builder.getClass().getDeclaredField("collisionSlots");
            tags.setAccessible(true);
            side.setAccessible(true);
            require(tags.getInt(builder) == row[1] && side.getInt(builder) == row[2]);
        }
        for (int invalid : new int[]{0, 16, 1024, 3584, 3585, 1156719}) {
            try {
                RatebraidLimiter.builder().withOptimizedRetryAwareTagIndex(invalid);
                throw new AssertionError();
            } catch (IllegalArgumentException expected) { }
        }
    }

    private static void testEpochs() {
        var q = new IndexedOverflow.LocalArena(8192, 64).stripe();
        var random = new Random(41);
        int[] codes = new int[32 * 96];
        long[] due = new long[codes.length];
        int[] fractions = new int[codes.length];
        long now = 0;
        int count = 0;
        for (int i = 0; i < codes.length; i++) {
            codes[i] = ((i / 96) << 16) | (1 + i % 96);
        }
        // Windows both sides of local changes, far idle jumps, and a full rebase.
        for (int wave = 0; wave < 100; wave++) {
            if (wave % 10 == 7) {
                now += (1L << 46) - 1;
            } else {
                now += (wave % 4 == 0 ? (1L << 34) - 1100000000L : 500000000L);
            }
            int start = random.nextInt(codes.length);
            for (int offset = 0; offset < codes.length; offset++) {
                int i = (start + offset) % codes.length;
                long at = now + offset * 150000L;
                if (due[i] > at || (due[i] == at && fractions[i] > 0)) {
                    continue;
                }
                fractions[i] = random.nextInt(256) * IndexedOverflow.QUANTUM;
                due[i] = at + 1000000000L;
                require(q.appendKey(i, codes[i], due[i], fractions[i], at, 0));
                if ((offset & 15) == 0) {
                    q.sweep(at, 0);
                }
            }
            now += codes.length * 150000L;
            if (wave % 10 == 8) {
                q.rebase(now);
                for (int i = 0; i < due.length; i++) {
                    if (due[i] < now) {
                        fractions[i] = 0;
                    }
                    due[i] = Math.max(0L, due[i] - now);
                }
                now = 0;
            }
            for (int i = 0; i < codes.length; i++) {
                if (due[i] < now || (due[i] == now && fractions[i] == 0)) {
                    continue;
                }
                int j = q.lookup(codes[i]);
                require(j > 0 && q.deadlineFor(codes[i], j) == due[i] && q.residue(j) == fractions[i]);
                count++;
            }
        }
        require(count == 234255);
    }

    private static void saturation() {
        var q = new IndexedOverflow.LocalArena(512, 8).stripe();
        var r = q.reserve();
        // Deliberate same routing code, not relying on random collisions.
        int code = 37;
        require(!q.interested(code));
        require(q.appendKey(101, code, 1000, 0, 0, 0));
        int pos = q.lookup(code);
        for (int i = 0; i < 8; i++) {
            for (int j = 0; j < 64; j++) {
                q.observe(pos, code, 300 + j, 1, 0);
            }
            require(q.interested(code));
            require(r.commit(i, code, 1500 + i, 0, 1, 0));
        }
        q.observe(pos, code, 404, 2, 0);
        require(!r.commit(9, code, 2000, 0, 2, 0));
        for (int i = 0; i < 8; i++) {
            int j = r.owner(i, code);
            require(j >= 0 && r.due[j] == 1500 + i);
        }
        for (int i = 0; i < 64; i++) {
            q.sweep(1300, 0);
        }
        require(q.lookup(code) == 0 && q.interested(code));
        q.rebase(1400);
        require(q.interested(code));
        require(!r.commit(8, code, 3000, 0, 99, 999999999));
        require(r.commit(8, code, 3000, 0, 100, 0));
        for (int i = 1; i < 9; i++) {
            require(r.owner(i, code) >= 0);
        }
    }

    @org.junit.jupiter.api.Test
    void checks() throws Exception {
        budget();
        testEpochs();
        saturation();
    }
}
