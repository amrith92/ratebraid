package io.ratebraid.core;

/** Only the disposable diagnostic build writes to these arrays. */
public final class GuardProbe {
    private static final ThreadLocal<long[]> CLOCK = ThreadLocal.withInitial(() -> new long[4]);

    private GuardProbe() {
    }

    public static void stall() {
        long[] sample = clock();
        if (sample[3] != 0) {
            sample[3] = 0;
            long deadline = System.nanoTime() + 1_000_000L;
            long left;
            while ((left = deadline - System.nanoTime()) > 0) {
                java.util.concurrent.locks.LockSupport.parkNanos(left);
            }
        }
    }

    public static long[] clock() {
        return CLOCK.get();
    }
}
