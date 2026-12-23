package bench;
import java.util.*;
import jdk.jfr.Recording;
import java.nio.file.Path;
import java.time.Duration;
public class Pressure {
    static long run(Workload w, String mode) throws Exception {
        var gate=Matched.open(new Matched.Input(w,null,16384,false),mode);
        long grants=0;
        for(int i=0;i<w.size();i++) if(gate.admit(w.time()[i],w.tenant()[i],w.account()[i])) grants++;
        return grants;
    }
    public static void main(String[] args) throws Exception {
        var a=Workload.load("churn");var b=Workload.load("returning");
        try (var rec=new Recording()) {
            rec.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(1));
            for(int i=0;i<8;i++)run(i%2==0?a:b,"combined");
            rec.start();
            long count=0;
            for(int i=0;i<40;i++)count+=run(i%2==0?a:b,"combined");
            rec.stop();rec.dump(Path.of(args[0]));
            System.out.println("4M offers, granted "+count);
        }
    }
}
