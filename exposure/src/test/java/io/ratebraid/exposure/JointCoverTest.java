package io.ratebraid.exposure;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JointCoverTest {
    private static JointCover plan(int h, boolean paired) {
        return new JointCover(1, h, Map.of("x", 5L), Map.of("x", 2L), Map.of("x", 4L), paired);
    }

    private static int simulate(int stock, int h, int mask) {
        int locked = 0;
        int jobs = 0;
        while (stock >= 5 && jobs < 12) {
            stock -= 5;
            locked++;
            if (locked > h) {
                int index = jobs - h;
                stock += ((mask >> index) & 1) == 0 ? 3 : 1;
                locked--;
            }
            jobs++;
        }
        return jobs;
    }

    @Test
    void enumerateEveryOrderAndOneUnitDeficit() {
        for (int h = 0; h < 9; h++) {
            for (boolean paired : new boolean[]{false, true}) {
                var profile = plan(h, paired);
                for (int n = 1; n <= 12; n++) {
                    int needed = profile.required("x", n).intValueExact();
                    int worst = 12;
                    for (int mask = 0; mask < 4096; mask++) {
                        if (paired && ((mask ^ (mask >> 1)) & 1365) != 1365) {
                            continue;
                        }
                        assertTrue(simulate(needed, h, mask) >= n);
                        worst = Math.min(worst, simulate(needed - 1, h, mask));
                    }
                    assertEquals(n - 1, worst);
                }
            }
        }
    }

    @Test
    void workBottleneckAndLimits() {
        assertEquals(BigInteger.valueOf(600), plan(7, false).required("x", 148));
        assertEquals(BigInteger.valueOf(598), plan(7, true).required("x", 194));
        assertEquals(BigInteger.valueOf(602), plan(7, true).required("x", 195));
        assertThrows(IllegalArgumentException.class, () -> plan(-1, true));
        assertThrows(IllegalArgumentException.class, () -> plan(0, true).required("x", -1));
        assertThrows(IllegalArgumentException.class, () -> new JointCover(0, 0,
                Map.of("x", 3L), Map.of("x", 0L), Map.of("x", 4L), true));
        assertTrue(plan(7, true).required("x", Long.MAX_VALUE).bitLength() > 63);
    }
}
