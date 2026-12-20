set -eu
python3 profile/pair.py
mkdir -p bench/short results/seeds
sed -e 's/N=100_000_000/N=5_120_000/' -e 's/105_000_000/5_376_000/g' -e 's/Frontier.seed=4;/Frontier.seed=Integer.getInteger("seed");/' -e 's/Random(92843)/Random(92843+Frontier.seed)/' bench/Affinity.java >bench/short/Affinity.java
sed -e 's/105000000/5376000/' -e 's/3906172/199922/' -e 's/Random(92843)/Random(92843+Integer.getInteger("seed"))/' -e 's/(tick+pass)/(tick+pass+Integer.getInteger("seed"))/' bench/twins/Twins.java >bench/short/Twins.java
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d bench/short bench/short/*.java bench/twins/Old*.java
for i in 11 12 13 14;do
  java -Dseed=$i -ea -XX:+UseSerialGC -XX:-UsePerfData -Xmx500m -cp 'bench/short:bench/classes:bench/lib/*' Twins >results/seeds/$i.csv 2>results/seeds/$i.log
done
