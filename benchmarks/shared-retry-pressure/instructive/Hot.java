package bench;
import instructive.agent.*;
import java.nio.file.*;
import java.util.*;
import java.io.*;
import io.ratebraid.core.TestSalts;
public class Hot {
 static long run(Workload w, int seed) throws Exception {
     TestSalts.reset(seed);
     var gate=Matched.open(new Matched.Input(w,null,16384,false),"combined");
     long grants=0;
     for(int i=0;i<w.size();i++) if(gate.admit(w.time()[i],w.tenant()[i],w.account()[i])) grants++;
     return grants;
 }
 static void dump(Path dir) throws Exception {
   System.out.println(Sampler.kindCounts());
   var ps = new ArrayList<InstructionProfile>();
   Sampler.forEachMethod(p->{if(p.total()>0) ps.add(p.snapshot());});
   ps.sort(Comparator.comparingLong(InstructionProfile::total).reversed());
   try (var h=new PrintStream(Files.newOutputStream(dir.resolve("hot.tsv")));
        var pcs=new PrintStream(Files.newOutputStream(dir.resolve("pc.tsv")))) {
     for(var p:ps) {
        h.printf("%d\t%d\t%d\t%s%n",p.total(),p.compileId(),p.compLevel(),p.name());
        if(p.name().startsWith("io.ratebraid")||p.name().startsWith("bench.")) {
          var code=p.machineCode();
          if(code.isPresent()) Files.write(dir.resolve(p.compileId()+".bin"),code.get());
          for(int i=0;i<p.profileLength();i+=p.bytesPerCount()) if(p.count(i)>0) pcs.printf("%d\t%d\t%d\t%s%n",(int)p.count(i),p.compileId(),i,p.name());
        }
     }
   }
 }
 public static void main(String[] args) throws Exception {
    var w=Workload.load(args[0]);var dir=Files.createDirectory(Path.of(args[1]));
    System.out.println("tracking="+Sampler.methodTrackingAvailable()+" code cache="+Sampler.codeCacheAvailable());
    for(int i=0;i<8;i++)run(w,4000+i);
    try(var r=Recorder.create(dir.resolve("profile.rec"))) {
        Sampler.resetCounts();
        if(!Sampler.start())throw new IllegalStateException("Instructive failed to start");
        long count=0,t=System.nanoTime();
        for(int i=0;i<Integer.parseInt(args[2]);i++)count+=run(w,5001+i%10);
        long end=System.nanoTime();Sampler.stop();
        System.out.println("grants="+count+" elapsed="+(end-t)+" ticks="+Sampler.cpuTicks());
        r.capture();
        dump(dir);
        if(Sampler.cpuTicks()==0) throw new IllegalStateException("no timer");
    }
 }
}
