import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;

// Same warm-up and resets for each JVM. Never share a live gate across arms.
public final class Warmed extends Study {
    static long gc() {
        long count=0;
        for (var gc: ManagementFactory.getGarbageCollectorMXBeans()) count+=gc.getCollectionCount();
        return count;
    }
    public static void main(String[] args) throws Exception {
        PrintStream out=System.out;
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        String side=System.getProperty("side");
        System.setProperty("side","64");
        Trial.main(new String[]{"1000000","3",args[2]});
        System.setProperty("side",side);
        Class.forName("io.ratebraid.core.Reset").getMethod("reset").invoke(null);
        System.setOut(out);
        System.gc();
        long count=gc();
        Trial.main(args);
        System.err.println("collections="+(gc()-count));
    }
}
