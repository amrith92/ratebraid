package io.ratebraid.benchmarks;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Reachable instance graph, shallow sizes supplied by the Java instrumentation
 * agent. Counts shared instance objects once, not an exclusive retained-heap size.
 * Excludes VM infrastructure roots and reference referents; fails on inaccessible
 * application/JDK instance fields. Run independently of latency measurements.
 */
public final class ArchetypeFootprint {
    static final class Graph {
        final IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();
        final Map<Class<?>, Field[]> fields = new HashMap<>();
        final Map<String, Long> excluded = new TreeMap<>();
        final ArrayDeque<Object> pending = new ArrayDeque<>();
        long bytes, arrays, objects;
        private boolean infrastructure(Object value) {
            return value instanceof Class<?> || value instanceof ClassLoader || value instanceof Thread
                    || value instanceof ThreadGroup || value instanceof Module
                    || value instanceof java.lang.invoke.MethodHandle || value instanceof java.lang.invoke.VarHandle
                    || value instanceof java.lang.invoke.MethodType;
        }
        void add(Object value) {
            if (value == null) {
                return;
            }
            if (infrastructure(value)) {
                excluded.merge(value.getClass().getName(), 1L, Long::sum);
                return;
            }
            if (seen.put(value, Boolean.TRUE) == null) {
                pending.push(value);
            }
        }
        Field[] refs(Class<?> type) {
            var result = new ArrayList<Field>();
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    if (c == Reference.class && f.getName().equals("referent")) {
                        excluded.merge("java.lang.ref.Reference.referent (field type)", 1L, Long::sum);
                        continue;
                    }
                    if (!f.trySetAccessible()) {
                        throw new IllegalStateException("Inaccessible instance field: " + f);
                    }
                    result.add(f);
                }
            }
            return result.toArray(Field[]::new);
        }
        void walk(Object root) throws IllegalAccessException {
            add(root);
            while (!pending.isEmpty()) {
                Object value = pending.pop();
                long shallow = ArchetypeFootprintAgent.instrument.getObjectSize(value);
                bytes += shallow; objects++;
                if (value.getClass().isArray()) {
                    arrays += shallow;
                    if (value instanceof Object[] a) {
                        for (Object item : a) {
                        add(item);
                    }
                    }
                } else {
                    for (Field f : fields.computeIfAbsent(value.getClass(), this::refs)) {
                        add(f.get(value));
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws IllegalAccessException {
        if (ArchetypeFootprintAgent.instrument == null) {
            throw new IllegalStateException("use -javaagent");
        }
        String engine = args[0], name = args[1];
        int count = Integer.parseInt(args[2]), universe = Integer.parseInt(args[3]);
        long seed = Long.parseLong(args[4]);
        int width = Integer.parseInt(args[5]), hot = Integer.parseInt(args[6]);
        var scenario = ArchetypeReplay.scenario(name);
        var trace = new ArchetypeReplay.Trace(scenario, count, universe, seed);
        var gate = ArchetypeReplay.gate(engine, scenario, width, hot);
        int allowed = 0, good = 0;
        for (int i = 0; i < count; i++) {
            var r = trace.at(i);
            if (gate.admit(r)) {
                 allowed++; if (r.good) {
                good++;
            }
        }
        }
        long entries = gate.entries();
        var graph = new Graph();
        graph.walk(gate);
        System.out.println("engine,scenario,attempts,universe,seed,width,hot,allowed,good,entries,objects," +
            "reachableBytes,arrayObjectBytes");
        System.out.printf("%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n", engine, name, count, universe,
                seed, width, hot, allowed, good, entries, graph.objects, graph.bytes, graph.arrays);
        System.err.println("Excluded infrastructure/reference edges: " + graph.excluded);
    }
}
