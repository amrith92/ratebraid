set -eu
java -m jdk.compiler/com.sun.tools.javac.Main -cp classes -d classes Affinity.java Measured.java Ready.java
java -ea -XX:+UseSerialGC -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -XX:-UsePerfData -Xmx2800m -Xmn64m -cp 'classes:lib/*' Ready >../results/ready.csv 2>../results/ready.log
