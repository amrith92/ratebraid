set -eu
dir=profile/$1
python3 profile/count.py "$1" "$2"
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/$1 -d "$dir/count" $dir/{PackedLedger,Measured}.java
taskset -c "${COUNT_CPUS:-2,3}" java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xmx2800m -Xmn64m -cp "$dir/count:bench/$1:bench/lib/*" Measured 100000000 105000000 100000000 FIXED "$dir/access.csv" >"$dir/counted.csv" 2>"$dir/count.log"
