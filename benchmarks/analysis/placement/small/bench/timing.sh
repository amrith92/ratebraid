set -euo pipefail
jvm=(java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xms192m -Xmx300m)
if [[ ${1:-} == cost ]];then
 echo method,seed,accepted_per_million,cpu_ns_attempt,allocated_bytes_attempt,samples,p50_ns,p99_ns,p999_ns >cost.csv
 for i in {1..7};do
  order="prior packed";if ((i%2==0));then order="packed prior";fi
  if ((i<=3));then order="$order hybrid rb exact sketch lru bc";fi
  for m in $order;do
   cp="classes:lib/*";mode=$m
   if [[ $m == rb ]];then cp="lib/*:classes";fi
   if [[ $m == prior ]];then cp="prior:classes:lib/*";mode=packed;fi
   "${jvm[@]}" -cp "$cp" Probe "$mode" "$i" |sed "s/^$mode,/$m,/" >>cost.csv
  done
 done
 exit
fi
echo method,workers,rate,slots,seed,grace_pct,offered,admitted,checked,unsafe,cpu_ns_per_call,samples,p50_ns,p99_ns,p999_ns,max_ns >churn.csv
for seed in 1 2 3;do
 for w in 1 4 8;do
  for r in 96000 192000;do
   order="prior packed";if (((seed+w+r/96000)%2==0));then order="packed prior";fi
   for m in $order;do
    cp="classes:lib/*"
    if [[ $m == prior ]];then cp="prior:classes:lib/*";fi
    "${jvm[@]}" -cp "$cp" Churn "$w" "$r" 112000 "$seed" 0 |sed "s/^/$m,/" >>churn.csv
   done
  done
 done
done
