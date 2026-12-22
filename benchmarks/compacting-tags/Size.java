import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;

/** Retained gate graph for this benchmark only. Requires the opens in run.sh. */
public final class Size {
    static Instrumentation ins;

    public static void premain(String a, Instrumentation i) {
        ins = i;
    }

    static long of(Object x) throws Exception {
        return walk(x, new IdentityHashMap<>());
    }

    static long walk(Object x, IdentityHashMap<Object, Boolean> seen) throws Exception {
        if (x == null || x instanceof Class<?> || x instanceof ClassLoader || x instanceof Thread
                || seen.put(x, true) != null) {
            return 0;
        }
        long n = ins.getObjectSize(x);
        Class<?> c = x.getClass();
        if (c.isArray()) {
            if (x instanceof Object[] a) {
                for (Object o : a) {
                    n += walk(o, seen);
                }
            }
        } else {
            for (; c != null; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                        f.setAccessible(true);
                        n += walk(f.get(x), seen);
                    }
                }
            }
        }
        return n;
    }
}
