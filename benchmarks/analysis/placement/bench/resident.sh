set -eu
java -m jdk.compiler/com.sun.tools.javac.Main -cp "classes:$(printf '%s:' lib/*.jar)" -d classes Resident.java
java -ea -Dlayout=FIXED -XX:-UsePerfData -XX:+UseSerialGC -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -Xmx3000m -Xmn64m -cp 'classes:lib/*' Resident aligned cold 100000000 4 86400 0 0 105000000 >../results/resident-fill.csv 2>../results/resident-fill.log
mv resident-FIXED.csv ../results/resident.csv
