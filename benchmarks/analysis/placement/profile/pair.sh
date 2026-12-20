set -eu
python3 profile/pair.py
cd bench
java -m jdk.compiler/com.sun.tools.javac.Main -cp classes -d twins twins/*.java
taskset -c "${PAIR_CPUS:-4-8}" java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xms160m -Xmx3900m -Xmn64m -cp 'twins:classes:lib/*' Twins >../results/twins.csv 2>../results/twins.log
