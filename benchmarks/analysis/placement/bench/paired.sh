set -eu
java -m jdk.compiler/com.sun.tools.javac.Main -cp classes -d classes Paired.java
java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xms160m -Xmx3900m -Xmn64m -cp 'classes:lib/*' Paired >../results/paired.csv 2>../results/paired.log
