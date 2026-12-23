package bench;

import java.nio.file.Path;
import java.util.List;
import jdk.jfr.consumer.RecordingFile;

public final class Samples {
    public static void main(String[] args) throws Exception {
        System.out.println("recording,samples,compactInclusive,expiredInclusive,acquireInclusive,"
                + "ledgerParks,ledgerParkNs,monitorEnters");
        for (String path : args) {
            long cpu=0, compact=0, expired=0, acquire=0, parks=0, duration=0, monitors=0;
            try (var recording = new RecordingFile(Path.of(path))) {
                while (recording.hasMoreEvents()) {
                    var event = recording.readEvent();
                    var trace = event.getStackTrace();
                    String name = event.getEventType().getName();
                    if (trace == null || !List.of("jdk.ExecutionSample", "jdk.ThreadPark",
                            "jdk.JavaMonitorEnter").contains(name)) continue;
                    var stack = trace.getFrames().stream().map(f -> f.getMethod().getType().getName()
                            + "." + f.getMethod().getName()).toList();
                    if (stack.stream().noneMatch(s -> s.startsWith("bench.") && s.contains(".lambda$sample$"))) {
                        continue;
                    }
                    boolean lock = stack.contains("io.ratebraid.core.PermitLedger.acquireWithSpins");
                    if (name.equals("jdk.ExecutionSample")) {
                        cpu++;
                        if (stack.contains("io.ratebraid.core.IndexedOverflow.compact")) compact++;
                        if (stack.contains("io.ratebraid.core.IndexedOverflow.expired")) expired++;
                        if (lock) acquire++;
                    } else if (name.equals("jdk.ThreadPark") && lock) {
                        parks++;
                        duration += event.getDuration().toNanos();
                    } else if (name.equals("jdk.JavaMonitorEnter")) {
                        monitors++;
                    }
                }
            }
            if (cpu == 0) throw new AssertionError(path);
            System.out.printf("%s,%d,%d,%d,%d,%d,%d,%d%n", path, cpu, compact, expired, acquire,
                    parks, duration, monitors);
        }
    }
}
