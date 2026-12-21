package io.ratebraid.benchmarks;

import java.lang.instrument.Instrumentation;

/** No dynamic attach; put this class in a JAR with a Premain-Class entry. */
public final class ArchetypeFootprintAgent {
    static volatile Instrumentation instrument;
    private ArchetypeFootprintAgent() { }
    public static void premain(String args, Instrumentation value) {
         instrument = value; }
}
