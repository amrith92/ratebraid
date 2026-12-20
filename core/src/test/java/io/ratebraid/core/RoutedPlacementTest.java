package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static io.ratebraid.core.OwnedAdmissionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class RoutedPlacementTest {
    private static PackedLedger ledger(int extra) throws Exception {
        var p = new PackedLedger(N + extra, 6, U, true, 0, 0, RATE, 0,
                true, false, true, true, true, false, true, true);
        Arrays.fill((long[]) field(p, "salts"), 0);
        return p;
    }

    private static long accept(PackedLedger p, long h, PackedLedger.Plan plan) {
        p.begin(false);
        return p.ownedFixed(h, p.fixedAddress(h, 0), p.fixedAddress(h, 1), plan);
    }

    // Choose a physical home without relying on collisions in an input distribution.
    private static long at(int home, int code) {
        long a = ((long) home << 43) | ((long) code << 10) | 7;
        return ((a ^ (a >>> 31)) * 0xf1de83e19937733dL) << 6;
    }

    @Test
    void sharedBitSurvivesUntilFinalRetirementAndMarkedHitBeatsFreeHome() throws Exception {
        var p = ledger(0);
        var plan = new PackedLedger.Plan();
        var buf = (ByteBuffer) field(p, "lines");
        int[] rotation = (int[]) field(p, "routes");
        int home = N / 32 - 1;
        for (int i = 0; i < 63; i++) {
            assertEquals(0, accept(p, at(home, i), plan));
        }
        p.advanceWall(999);
        assertEquals(0, accept(p, at(home, 63), plan));
        p.advanceWall(DAY - 999);
        int alt = (home + rotation[7]) % (N / 32);
        for (int j = 0; j < 31; j++) {
            assertEquals(0, accept(p, at(alt, j + 97), plan));
            assertEquals(128, buf.getLong(home * 64 + 32) & 0xffffffffL);
            assertEquals(999, accept(p, at(home, 63), plan));
        }
        p.advanceWall(999);
        assertEquals(0, accept(p, at(alt, 201), plan));
        assertEquals(0, buf.getLong(home * 64 + 32) & 0xffffffffL);
        assertEquals(0, accept(p, at(home, 63), plan));
        assertEquals(DAY, accept(p, at(home, 63), plan));
    }

    @Test
    void saturateEightDestinationsAndReserveThenRecoverAcrossTranslation() throws Exception {
        var p = ledger(0);
        var plan = new PackedLedger.Plan();
        var buf = (ByteBuffer) field(p, "lines");
        long remaining = 4 * FixedPointQuota.MAX - DAY / 2;
        while (remaining > 0) {
            long step = Math.min(remaining, 2 * DAY);
            p.advanceWall(step);
            remaining -= step;
        }
        for (int i = 0; i < 352; i++) {
            assertEquals(0, accept(p, at(0, i), plan));
        }
        assertEquals(DAY, accept(p, at(0, 352), plan));
        assertEquals(96, p.reserveWrites);
        assertEquals(1, p.reserveFull);
        assertEquals(PackedLedger.routeMask(7), (int) buf.getLong(32));
        p.advanceWall(DAY - 1);
        for (int i = 0; i <= 352; i++) {
            assertEquals(1, accept(p, at(0, i), plan));
        }
        p.advanceWall(1);
        for (int i = 0; i < 352; i++) {
            assertEquals(0, accept(p, at(0, 500 + i), plan));
            assertEquals(DAY, accept(p, at(0, 500 + i), plan));
        }
        assertEquals(96, p.reserveReuses);
        p.begin(true);
        assertEquals(0, buf.getLong(32));
        assertEquals(0, accept(p, at(0, 500), plan));
    }

    // Rebuild the entire directory independently from occupied physical rows.
    private static void audit(PackedLedger p) throws Exception {
        var buf = (ByteBuffer) field(p, "lines");
        int[] rotation = (int[]) field(p, "routes");
        int groups = buf.capacity() / 64;
        int[] expected = new int[groups];
        for (int set = 0; set < groups; set++) {
            int used = PackedLedger.lengthOf(buf.getLong(set * 64 + 32));
            for (int j = 0; j < used; j++) {
                int c = (int) (buf.getLong(set * 64 + 48 + (j / 16) * 8) >>> (4 * (j & 15) + 1)) & 7;
                if (c > 0) {
                    int tag = (int) (buf.getLong(set * 64 + (j / 8) * 8) >>> (8 * (j & 7))) & 255;
                    int bit = PackedLedger.routeBit(c, tag);
                    expected[Math.floorMod(set - rotation[bit], groups)] |= 1 << bit;
                }
            }
        }
        for (int i = 0; i < groups; i++) {
            assertEquals(expected[i], (int) buf.getLong(i * 64 + 32));
        }
    }

    @Test
    void reconstructDirectoryAndCheckEveryOutstandingDebtAtPressure() throws Exception {
        var p = ledger(3);
        var plan = new PackedLedger.Plan();
        int n = N + 20000;
        boolean[] live = new boolean[n];
        for (int epoch = 0; epoch < 2; epoch++) {
            for (int k = 0; k < n; k++) {
                long h = PrimitiveHotCache.mix(epoch * (long) n + k);
                long delay = accept(p, h, plan);
                live[k] = delay == 0;
                if (delay != 0) {
                    assertEquals(DAY, delay);
                }
            }
            audit(p);
            p.advanceWall(DAY - 1);
            for (int k = 0; k < n; k++) {
                if (live[k]) {
                    long key = epoch * (long) n + k;
                    assertTrue(p.contains(key));
                    assertEquals(1, accept(p, PrimitiveHotCache.mix(key), plan));
                }
            }
            p.advanceWall(1);
        }
        assertTrue(p.reserveFull > 0 && p.reserveReuses > 0);
    }

    @Test
    void zeroPayloadAndTranslatedHoleDoNotHideLaterReserveDebt() throws Exception {
        var p = ledger(0);
        var plan = new PackedLedger.Plan();
        long remaining = 4 * FixedPointQuota.MAX - DAY - (1L << 40);
        while (remaining > 0) {
            long step = Math.min(remaining, 2 * DAY);
            p.advanceWall(step);
            remaining -= step;
        }
        for (int i = 1; i <= 256; i++) {
            assertEquals(0, accept(p, ((i * 1024L) * 0xf1de83e19937733dL) << 6, plan));
        }
        assertEquals(0, accept(p, 0, plan));
        assertEquals(DAY, accept(p, 0, plan));
        p.advanceWall((1L << 40) + 90);
        long last = (257 * 1024L * 0xf1de83e19937733dL) << 6;
        assertEquals(0, accept(p, last, plan));
        assertEquals(2, p.reserveWrites);
        p.advanceWall(DAY - 90);
        long[] reserve = (long[]) field(field(p, "reserve"), "rows");
        assertEquals(0, reserve[1]);
        assertTrue(reserve[0] != 0 && reserve[3] != 0);
        assertEquals(90, accept(p, last, plan));
        assertEquals(0, accept(p, 0, plan));
        assertEquals(90, accept(p, last, plan));
        p.begin(true);
        assertEquals(0, accept(p, last, plan));
    }
}
