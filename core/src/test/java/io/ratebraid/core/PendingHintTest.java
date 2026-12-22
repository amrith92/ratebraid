package io.ratebraid.core;

/** The two saturated eight-way sets reconstructed from the 100M replay. */
public class PendingHintTest {
    static final long ONE = 1_000_000_000L;
    static void check(boolean b) {
        if (!b) {
            throw new AssertionError();
        }
    }

    // Codes in first-observation order. A later collision in the same set used
    // to replace the hint for the last free group before its winner returned.
    static void checkSet(int[] codes, int[] paid, int trigger, int waiting) {
        CollisionReserve r = new CollisionReserve(4096, 16384);
        for (int i = 0; i < 8; i++) {
            r.markPending(codes[i], 500L + i, 0, ONE + 500L + i);
        }
        for (int i : paid) {
            check(r.commit(i, codes[i], 2 * ONE, 0, ONE, 0));
        }
        r.markPending(trigger, ONE + 10, 0, 2 * ONE + 10);
        check(r.commit(waiting, codes[waiting], 2 * ONE, 0, ONE + 20, 0));
        for (int i : paid) {
            check(r.owner(i, codes[i]) >= 0);
        }
        check(r.owner(waiting, codes[waiting]) >= 0);
    }

    static void placement17() {
        // Witness rotation separates the two names in group 808174785.
        checkSet(new int[]{1065665628, 118601822, 243107959, 677765604,
                        176840339, 565848627, 348548058, 207265724},
                new int[]{0, 1, 4, 7, 2}, 808174785, 6);
    }

    static void placement43() {
        // A third name shares the first owner's group.
        checkSet(new int[]{370621440, 129589117, 584966114, 651916656,
                        165680006, 622794693, 30917165, 605921066},
                new int[]{1, 0, 3}, 370621440, 7);
    }

    static void rollover() {
        CollisionReserve r = new CollisionReserve(8, 32);
        for (int i = 1; i <= 8; i++) {
            r.markPending(i, 0, 0, ONE);
        }
        check(r.owner(ONE, 1) < 0); // the protection timestamp is not an identity
        r.rebase(ONE - 1);
        check(r.owner(1, 1) < 0);
        r.markPending(9, 1, 0, ONE + 1);
        check(!r.commit(10, 9, 500, 0, 1, 0));
        r.markPending(9, 2, 0, ONE + 2);
        check(r.commit(10, 9, 500, 1, 2, 0));
        r.rebase(500);
        check(r.owner(10, 9) >= 0);
        check(!r.commit(10, 9, 800, 0, 0, 0));
        check(r.commit(10, 9, 800, 0, 0, 1));
        for (int i = 10; i < 100; i++) {
            r.markPending(i, 1, 0, ONE + 1);
        }
        check(r.owner(10, 9) >= 0);
    }

    @org.junit.jupiter.api.Test
    void checks() {
        placement17();
        placement43();
        rollover();
    }
}
