package io.ratebraid.exposure;

import io.ratebraid.exposure.DemandBalancer.Meter;
import io.ratebraid.exposure.DemandBalancer.Sample;
import io.ratebraid.exposure.ExposureLedger.Fence;
import io.ratebraid.exposure.RegretBalancer.Limits;
import io.ratebraid.exposure.WeightedEscrow.Transfer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static java.lang.Math.max;
import static java.lang.Math.min;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegretBalancerTest {
    private static Sample sample(int id, long a, long b) {
        return new Sample("dep", id, new Fence("book", "owner", 1), 1, 0,
                Map.of("x", new Meter("x", a, 0, 0), "y", new Meter("y", b, 0, 0)), Map.of());
    }

    private record Stock(int x, int y) {
        Stock add(int a, int b) {
            return new Stock(x + a, y + b);
        }

        int capacity(JointCover c) {
            int n = 0;
            while (c.required("x", n + 1).intValueExact() <= x && c.required("y", n + 1).intValueExact() <= y) {
                n++;
            }
            return n;
        }
    }

    private record Action(int x, int y, int left, int right) {
        int score(int a, int b, int z, int w, int u, int v) {
            return min(left, min(z, a) + u) + min(right, min(w, b) + v);
        }
    }

    private static int delta(Transfer t, String id) {
        return t.charges().stream().filter(q -> q.budget().equals(id))
                .mapToInt(q -> (t.from() == 0 ? 1 : -1) * Math.toIntExact(q.amount())).sum();
    }

    private static void check(JointCover c, Stock a, Stock b, int pre, int post) {
        List<Action> actions = new ArrayList<>();
        for (int x = -max(0, b.x - 2); x <= max(0, a.x - 2); x++) {
            for (int y = -max(0, b.y - 2); y <= max(0, a.y - 2); y++) {
                if (x * y >= 0) {
                    actions.add(new Action(x, y, a.add(-x, -y).capacity(c), b.add(x, y).capacity(c)));
                }
            }
        }
        var l = sample(0, a.x, a.y);
        var r = sample(1, b.x, b.y);
        var s = new RegretBalancer(c);
        var p = new Limits(pre, post);
        var q = new Limits(post, pre);
        var decision = s.decide(l, r, p, q);
        assertEquals(decision, s.decide(r, l, q, p));
        int dx = decision.transfer().map(t -> delta(t, "x")).orElse(0);
        int dy = decision.transfer().map(t -> delta(t, "y")).orElse(0);
        int picked = -1;
        int best = Integer.MAX_VALUE;
        int ca = a.capacity(c);
        int cb = b.capacity(c);
        for (Action action : actions) {
            int worst = enumerate(actions, action, ca, cb, pre, post);
            best = min(best, worst);
            if (action.x == dx && action.y == dy) {
                picked = worst;
            }
            if (action.x == 0 && action.y == 0) {
                assertEquals(worst, decision.withoutTransfer());
            }
        }
        assertEquals(best, picked);
        assertEquals(best, decision.worstRegret());
    }

    private static int enumerate(List<Action> actions, Action chosen, int a, int b, int pre, int post) {
        int worst = 0;
        for (int z = 0; z <= pre; z++) {
            for (int w = 0; w <= post; w++) {
                for (int u = 0; u <= post; u++) {
                    for (int v = 0; v <= pre; v++) {
                        int actual = chosen.score(a, b, z, w, u, v);
                        for (Action t : actions) {
                            worst = max(worst, t.score(a, b, z, w, u, v) - actual);
                        }
                    }
                }
            }
        }
        return worst;
    }

    @Test
    void matchesEverySmallTransferAndDemandSplit() {
        for (int live = 0; live <= 1; live++) {
            for (boolean paired : List.of(true, false)) {
                var c = new JointCover(1, live, Map.of("x", 2L, "y", 2L), Map.of("x", 1L, "y", 2L),
                        Map.of("x", 2L, "y", 1L), paired);
                for (int i = 0; i < 36; i++) {
                    for (int j = 0; j < 36; j++) {
                        Stock a = new Stock(i / 6, i % 6);
                        Stock b = new Stock(j / 6, j % 6);
                        check(c, a, b, 2, 2);
                        check(c, a, b, 0, 3);
                    }
                }
            }
        }
    }

    @Test
    void extremesAndPermanentPartition() {
        var one = Map.of("x", 1L, "y", 1L);
        var s = new RegretBalancer(new JointCover(1, 0, one, one, one, true));
        var a = sample(0, Long.MAX_VALUE, Long.MAX_VALUE);
        var b = sample(1, 0, 0);
        var pre = new Limits(Long.MAX_VALUE, 0);
        var any = RegretBalancer.UNRESTRICTED;
        assertTrue(s.decide(a, b, pre, pre).transfer().isEmpty());
        assertEquals(Long.MAX_VALUE / 2, s.decide(a, b, any, any).worstRegret());
        assertThrows(IllegalArgumentException.class, () -> new Limits(-1, 0));
    }
}
