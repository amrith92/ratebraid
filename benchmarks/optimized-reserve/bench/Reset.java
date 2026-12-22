package io.ratebraid.core;
public final class Reset {
    public static void reset(){
        Seed.SALTS.setSeed(Long.getLong("salt",17L));
        PressureSeed.R.setSeed(Long.getLong("salt",17L)+1979);
    }
}
