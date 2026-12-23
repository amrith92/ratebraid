package io.ratebraid.exposure;

import io.ratebraid.exposure.DemandBalancer.Meter;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static java.lang.Math.max;
import static java.lang.Math.min;
import static java.math.BigInteger.valueOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DelayBoundTest {
    // Enumerate request sequences of unit actual cost and maximum hold, including all arrival cuts.
    private static int worst(int a, int b, int w, int sent, int u, int v, int early) {
        int loss = 0;
        for (int x = 0; x <= u; x++) {
            for (int y = 0; y <= v; y++) {
                for (int z = 0; z <= min(y, early); z++) {
                    int donor = min(x, max(0, a - sent - w + 1));
                    int before = min(z, max(0, b - w + 1));
                    int after = min(y - z, max(0, b - before + sent - w + 1));
                    loss = max(loss, min(a + b, x + y) - donor - before - after);
                }
            }
        }
        return loss;
    }

    private static void check(int a, int b, int w, int u, int v, int early) {
        int best = Integer.MAX_VALUE;
        int amount = 0;
        for (int cap = 0; cap <= a - w + 1; cap++) {
            int loss = worst(a, b, w, cap, u, v, early);
            if (loss < best) {
                best = loss;
                amount = cap;
            }
            assertEquals(amount, DelayBound.choose(a, b, w, cap, valueOf(u), valueOf(v), valueOf(early)));
        }
    }

    @Test
    void smallestOptimalTransfer() {
        for (int w = 1; w <= 4; w++) {
            for (int a = w - 1; a <= 7; a++) {
                for (int b = 0; b <= 7; b++) {
                    for (int u = 0; u <= 6; u++) {
                        for (int v = 0; v <= 6; v++) {
                            for (int e = 0; e <= v; e++) {
                                check(a, b, w, u, v, e);
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void protectLiveReservations() {
        var maxima = Map.of("work", 5L);
        var actual = Map.of("work", 3L);
        var guard = new DelayBound(1, maxima, 7, actual);
        Meter sender = new Meter("inference", 400, 12, 5);
        Meter receiver = new Meter("inference", 50, 108, 5);
        assertEquals(31, guard.floor("work", sender));
        // Effective receiver stock is 32. Of 224 missing units, 116 are lost before delivery.
        assertEquals(108, guard.donation("work", sender, receiver));
        assertThrows(IllegalArgumentException.class, () -> new DelayBound(1, maxima, 7, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new DelayBound(1, maxima, 7, Map.of("work", 6L)));
        var huge = new DelayBound(1, Map.of("work", Long.MAX_VALUE), 7, actual);
        assertEquals(Long.MAX_VALUE, huge.floor("work", sender));
    }

    @Test
    void extremeWeightsAndDelay() {
        var plan = new DelayBound(Integer.MAX_VALUE, Map.of("x", 1L));
        var idle = new Meter("u", Long.MAX_VALUE, 0, 0);
        var hot = new Meter("u", 0, Long.MAX_VALUE, 1);
        assertEquals(Long.MAX_VALUE, plan.floor("x", hot));
        assertEquals(0, plan.donation("x", idle, hot));
        assertEquals(Long.MAX_VALUE - 1, new DelayBound(0, plan.maximum()).donation("x", idle, hot));
        assertThrows(IllegalArgumentException.class, () -> new DelayBound(-1, plan.maximum()));
        assertThrows(IllegalArgumentException.class, () -> new DelayBound(0, Map.of("x", 0L)));
        assertThrows(IllegalArgumentException.class, () -> plan.floor("other", hot));
        assertThrows(IllegalArgumentException.class, () -> plan.floor("x", new Meter("u", 2, 2, 2)));
    }
}
