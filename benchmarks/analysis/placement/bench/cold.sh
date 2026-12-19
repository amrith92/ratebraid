set -eu
for shape in cold mixed;do
 for m in exact rb packed;do
   if test -s ../results/$m-$shape.csv;then continue;fi
   args="0 120000000 0";cp='tools:prior:lib/*'
   if [[ $m == rb ]];then args="4 20000000 65536";cp='lib/*:tools:prior';fi
   if [[ $m == packed ]];then args="0 0 105000000";fi
   java -ea -XX:-UsePerfData -XX:+UseSerialGC -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -Xmx3700m -Xmn64m -cp "$cp" Frontier "$m" "$shape" 100000000 4 86400 $args >../results/$m-$shape.csv 2>../results/$m-$shape.log
 done
done
