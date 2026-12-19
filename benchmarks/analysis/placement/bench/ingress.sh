set -eu
java -m jdk.compiler/com.sun.tools.javac.Main -cp classes -d classes Ingress.java
java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xmx2800m -Xmn64m -cp 'classes:lib/*' Ingress FIXED >../results/ingress.csv 2>../results/ingress.log
