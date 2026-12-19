set -eu
python3 rolling.py
java -m jdk.compiler/com.sun.tools.javac.Main -cp classes -d classes Rolling.java
java -ea -XX:+UseSerialGC -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -XX:-UsePerfData -Xmx2800m -Xmn64m -cp 'classes:lib/*' Rolling >../results/rolling.csv 2>../results/rolling.log
