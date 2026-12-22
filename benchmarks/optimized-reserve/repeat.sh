set -euo pipefail
sed -e '/long count=gc();/a\        var jit=ManagementFactory.getCompilationMXBean(); long start=jit.getTotalCompilationTime();' -e '/System.err.println("collections=/a\        System.err.println("compileMillis="+(jit.getTotalCompilationTime()-start));' bench/Warmed.java > "$W/Warmed.java"
javac -cp "$W/control:$W/fallback:$W/bin:$CP" -d "$W/bin" "$W/Warmed.java" bench/Reset.java
lscpu > results/host.txt
for round in 1 2 3 4 5 6;do
  for s in 43 103 17;do
    arms=(control optimized)
    if (( (round+s/10)%2 ));then arms=(optimized control);fi
    for arm in "${arms[@]}";do
      overlay=$W/control
      if [[ $arm == optimized ]]; then overlay="$W/opt:$W/paired";fi
      name=1000000-$s-$round-$arm
      echo "start $name"
      OVERLAY="$W/fallback:$overlay" bash bench/java.sh -Xms512m -Xmx512m -Xbatch -Dsalt=$s -Dside=64 Warmed 1000000 3 1 >results/$name.csv 2>results/$name.log
    done
  done
done
