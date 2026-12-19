set -eu
for shape in cold mixed;do
 for seed in 4 5 6;do
   for n in 10000 100000 1000000;do
    period=3600; if [[ $n == 10000 ]];then period=1;fi
    for pct in 106 112;do
     bash run.sh packed "$shape" "$n" "$seed" "$period" 0 0 $((n*pct/100))
    done
   done
 done
 for n in 1000000 10000000; do
   bash run.sh packed "$shape" "$n" 1 3600 0 0 $((n*106/100))
   bash run.sh exact "$shape" "$n" 1 3600 0 $((n*12/10)) 0
   bash run.sh rb "$shape" "$n" 1 3600 4 $((n/5)) 65536
   bash run.sh hybrid "$shape" "$n" 1 3600 4 $((n/50)) $((n*112/100))
 done
done
