package io.ratebraid.core;
/** Disposable benchmark overlay only, never include in distributed artifacts. */
public final class TestSalts {
    private static final java.util.Random rng = new java.util.Random();
    public static void reset(long seed) { rng.setSeed(seed); }
    public static long next() { return rng.nextLong(); }
}
