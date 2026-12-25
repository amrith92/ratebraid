import java.nio.file.Path;
import java.util.*;
import jdk.jfr.consumer.RecordingFile;

/** Inclusive samples count a method at most once in a stack. */
class Report {
    public static void main(String[] args) throws Exception {
        var counts = new TreeMap<String,Integer>();
        int samples = 0;
        try (var file = new RecordingFile(Path.of(args[0]))) {
            while (file.hasMoreEvents()) {
                var event = file.readEvent();
                if (!event.getEventType().getName().equals("jdk.ExecutionSample")
                        || event.getStackTrace() == null) continue;
                var methods = new HashSet<String>();
                for (var frame : event.getStackTrace().getFrames()) {
                    var method = frame.getMethod();
                    methods.add(method.getType().getName() + "." + method.getName());
                }
                if (!methods.contains("bench.Pressure.run")) continue;
                samples++;
                for (String method : methods) {
                    if (method.startsWith("io.ratebraid.")) counts.merge(method, 1, Integer::sum);
                }
            }
        }
        System.out.println("method,inclusiveSamples,totalSamples");
        for (var e : counts.entrySet()) System.out.println(e.getKey()+","+e.getValue()+","+samples);
    }
}
