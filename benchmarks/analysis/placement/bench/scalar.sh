set -eu
java -m jdk.compiler/com.sun.tools.javac.Main -cp classes -d classes Measured.java
java -ea -XX:-UsePerfData -XX:+UseSerialGC -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -Xmx2800m -Xmn64m -cp 'classes:lib/*' Measured 100000000 105000000 100000000 FIXED >../results/scalar.csv 2>../results/scalar.log
