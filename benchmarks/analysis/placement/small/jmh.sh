set -euo pipefail
mkdir -p jmh-classes measured-jmh
sha256sum -c jmh.sha256
java -XX:-UsePerfData --add-modules jdk.unsupported -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -proc:full -cp "bench/classes:$(printf '%s:' jmh-lib/*.jar)" -d jmh-classes engine/benchmarks/src/jmh/java/io/ratebraid/benchmarks/PackedChurnBenchmark.java
for m in packed prior;do
 cp=bench/classes
 if [[ $m == prior ]];then cp=bench/prior;fi
 java -Djava.io.tmpdir=$PWD/measured-jmh -XX:-UsePerfData -cp "jmh-classes:$cp:jmh-lib/*:bench/lib/*" org.openjdk.jmh.Main '.*PackedChurnBenchmark.churn' -t 1 -bm avgt -f 3 -wi 3 -i 4 -rf json -rff measured-jmh/$m.json -jvmArgsAppend '-ea -XX:-UsePerfData -Xmx192m -Xms192m -XX:+UseSerialGC' >measured-jmh/$m.log
done
