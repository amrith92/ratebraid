set -eu
for m in ALIGNED PRIMARY SHARED FIXED; do
  name=control-$m
  cp='tools:prior:lib/*'
  if [[ $m == FIXED ]];then cp='classes:lib/*';name=fixed;fi
  java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xmx3000m -Xmn64m -cp "$cp" Affinity "$m" >../results/$name.csv 2>../results/$name.log
done
