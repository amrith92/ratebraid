set -eu
java -m jdk.compiler/com.sun.tools.javac.Main -cp classes -d classes Footprint.java
for i in 1 2 3;do
 java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xms160m -Xmx2800m -Xmn64m -XX:TLABSize=2048 -XX:-ResizeTLAB -cp 'classes:lib/*' Footprint >../results/footprint-$i.csv
done
