package bench;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executors;
import jdk.jfr.Recording;

/** Run separately from timing measurements. */
public final class RecordBurst {
    public static void main(String[] args) throws Exception {
        try (var pool = Executors.newFixedThreadPool(8); var r = new Recording()) {
            for (String event : new String[]{"jdk.ThreadPark", "jdk.JavaMonitorEnter"}) {
                r.enable(event).withThreshold(Duration.ofNanos(10000)).withStackTrace();
            }
            r.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(1));
            for (int round = -5; round <= 24; round++) {
                if (round == 1) r.start();
                Contention.sample(pool, round, args[0], 8, "hot-tenant");
            }
            r.stop();
            r.dump(Path.of(args[1]));
        }
    }
}
