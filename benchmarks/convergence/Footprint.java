package io.ratebraid.core;

import java.lang.instrument.Instrumentation;
import java.lang.ref.Reference;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;

/** Shallow sizes of unique instance objects reachable from the limiter. */
public final class Footprint {
    private static Instrumentation agent;
    public static void premain(String args, Instrumentation value) {
        agent = value;
    }
    static long bytes(Object root) throws IllegalAccessException {
        var seen = new IdentityHashMap<Object, Boolean>();
        var todo = new ArrayDeque<Object>();
        todo.push(root);
        long bytes = 0;
        while (!todo.isEmpty()) {
            var x = todo.pop();
            if (x instanceof Class<?> || x instanceof Thread || x instanceof ClassLoader
                    || x instanceof Module || seen.put(x, true) != null) {
                continue;
            }
            bytes += agent.getObjectSize(x);
            if (x instanceof Object[] array) {
                for (Object item : array) {
                    if (item != null) {
                        todo.push(item);
                    }
                }
            } else if (!x.getClass().isArray()) {
                for (Class<?> c = x.getClass(); c != null; c = c.getSuperclass()) {
                    for (var f : c.getDeclaredFields()) {
                        if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()
                                || c == Reference.class && f.getName().equals("referent")) {
                            continue;
                        }
                        f.setAccessible(true);
                        var value = f.get(x);
                        if (value != null) {
                            todo.push(value);
                        }
                    }
                }
            }
        }
        return bytes;
    }
}
