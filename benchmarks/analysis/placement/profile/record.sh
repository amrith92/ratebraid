set -eu
dir=profile/$1
mkdir -p "$dir"
sed -e 's/public final class Measured/public final class Profiled/' -e '/long startCpu=/i\        var rec=new jdk.jfr.Recording();rec.enable("jdk.ExecutionSample").withPeriod(java.time.Duration.ofMillis(2));rec.start();' -e '/^        Arrays.sort(lat);/i\        rec.stop();rec.dump(java.nio.file.Path.of(args[4]));rec.close();' bench/Measured.java >$dir/Profiled.java
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/$1 -d "$dir" $dir/Profiled.java
taskset -c "${JFR_CPUS:-0,1}" java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xmx2800m -Xmn64m -cp "$dir:bench/$1:bench/lib/*" Profiled 100000000 105000000 100000000 FIXED "$dir/record.jfr" >"$dir/run.csv" 2>"$dir/run.log"
java -m jdk.jfr/jdk.jfr.internal.tool.Main print --stack-depth 15 --events jdk.ExecutionSample "$dir/record.jfr" |gzip >"$dir/samples.gz"
