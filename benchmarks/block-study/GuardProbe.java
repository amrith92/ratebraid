package io.ratebraid.core;

/** Only the disposable diagnostic build writes to these arrays. */
public final class GuardProbe {
    private static final ThreadLocal<long[]> CLOCK = ThreadLocal.withInitial(() -> new long[3]);

    private GuardProbe() {
    }

    public static long[] clock() {
        return CLOCK.get();
    }
}
