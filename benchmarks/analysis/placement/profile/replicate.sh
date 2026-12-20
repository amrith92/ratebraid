set -eu
python3 profile/pair.py
mkdir -p bench/replicate
sed -e 's/Frontier.seed=4;/Frontier.seed=17;/' -e 's/Random(92843)/Random(92860)/' bench/Affinity.java >bench/replicate/Affinity.java
sed -e 's/Random(92843)/Random(92860)/' -e 's/(tick+pass)/(tick+pass+1)/' bench/twins/Twins.java >bench/replicate/Twins.java
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d bench/replicate bench/replicate/*.java bench/twins/Old*.java
taskset -c "${PAIR_CPUS:-4-8}" java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xms160m -Xmx3900m -Xmn64m -cp 'bench/replicate:bench/classes:bench/lib/*' Twins >results/twins17.csv 2>results/twins17.log
