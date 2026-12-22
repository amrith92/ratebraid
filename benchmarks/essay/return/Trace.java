package io.ratebraid.core;

/** Diagnostic only. One caller, one account policy, constant burst of one. */
public final class Trace {
    public static final boolean ROLL = Boolean.getBoolean("roll");
    static final java.util.Random salts = new java.util.Random(Long.getLong("saltSeed", 17L));
    public static int reason;
    public static long spills, full, pool;
    static long adjust(long key, long window) {
        return ROLL ? key ^ (window * 0x9e3779b97f4a7c15L) : key;
    }
}
