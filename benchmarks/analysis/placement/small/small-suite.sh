set -eu
cd bench
bash small.sh >small.out
bash stress.sh
for m in packed prior;do java -ea -Xmx192m -XX:+UseSerialGC -XX:-UsePerfData -cp "$m:classes:lib/*" RouteTrace "$m" >trace-$m.csv;done
bash timing.sh cost
bash headroom.sh
bash timing.sh churn
cd ..
bash jmh.sh
