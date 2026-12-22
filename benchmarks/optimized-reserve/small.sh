set -euo pipefail
javac -cp "$W/control:$W/fallback:$W/bin:$CP" -d "$W/bin" bench/{Warmed,Reset}.java
lscpu > results/host.txt
for n in 1000000 10000000; do
  step=1; side=64
  if [[ $n == 10000000 ]];then step=64; side=512;fi
  for round in 1 2;do
    for s in 17 43 103;do
      arms=(control optimized)
      if [[ $round == 2 ]];then arms=(optimized control);fi
      for arm in "${arms[@]}";do
        overlay=$W/control
        if [[ $arm == optimized ]]; then overlay="$W/opt:$W/paired";fi
        name=$n-$s-$round-$arm
        echo "start $name"
        OVERLAY="$W/fallback:$overlay" bash bench/java.sh -Dsalt=$s -Dside=$side Warmed $n 3 $step >results/$name.csv 2>results/$name.log
      done
    done
  done
done
