set -eu
mkdir -p profile/native
gcc -O2 -fPIC -shared -Wall profile/perf.c -o profile/native/libmeasure.so
sed -e 's/public final class Measured {/public final class Counters { static native void startEvents(); static native void stopEvents(); static {System.loadLibrary("measure");}/' -e '/long startCpu=/i\        startEvents();' -e '/^        Arrays.sort(lat);/i\        stopEvents();' bench/Measured.java >profile/native/Counters.java
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d profile/native profile/native/Counters.java
for mode in base slide;do
 dir=profile/$mode
 mkdir -p "$dir"
 taskset -c "${PERF_CPUS:-2,3}" java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xmx2800m -Xmn64m -Djava.library.path=profile/native -cp "profile/native:bench/$mode:bench/lib/*" Counters "${LIVE:-100000000}" "${SLOTS:-105000000}" "${LIVE:-100000000}" FIXED >$dir/native.csv 2>$dir/native.log
 grep '^PERF,' $dir/native.log |cut -d, -f2- >$dir/events.csv
done
