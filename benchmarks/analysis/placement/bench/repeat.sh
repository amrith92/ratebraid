set -euo pipefail
mkdir -p repeats
sed -e 's/N=100_000_000/N=5_120_000/' -e 's/105_000_000/5_376_000/g' -e 's/Frontier.seed=4;/Frontier.seed=Integer.getInteger("seed");/' -e 's/Random(92843)/Random(92843+Frontier.seed)/' Affinity.java >repeats/Affinity.java
java -m jdk.compiler/com.sun.tools.javac.Main -cp classes -d repeats repeats/Affinity.java
for seed in 11 12 13 14;do
  order=(ALIGNED PRIMARY FIXED)
  for i in 0 1 2;do
    m=${order[$(((seed-11+i)%3))]}
    java -ea -Dseed=$seed -XX:-UsePerfData -XX:+UseSerialGC -Xmx320m -cp 'repeats:classes:lib/*' Affinity "$m" >repeats/$m-$seed.csv 2>repeats/$m-$seed.log
  done
done
