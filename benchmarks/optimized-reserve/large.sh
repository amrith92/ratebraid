set -euo pipefail
lscpu > results/host.txt
for s in 43 17 103;do
  for arm in control optimized;do
    overlay=$W/control
    record=true
    if [[ $arm == optimized ]];then overlay="$W/opt:$W/paired"; record=false;fi
    echo "start $arm $s"
    OVERLAY="$W/fallback:$overlay" bash bench/java.sh -Drecord=$record -Dsalt=$s -Dside=4096 Matched 100000000 2 64 >results/$arm-$s.csv 2>results/$arm-$s.log
    tail -4 results/$arm-$s.log
  done
done
