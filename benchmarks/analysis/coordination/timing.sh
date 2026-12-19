out="$D/final"
mkdir -p "$out"
run_jmh() {
 local engine=$1 threads=$2 filter=$3 name=$4 forks=$5
 shift 5
 java -cp "$D/jmh:$CP" org.openjdk.jmh.Main "$filter" -t "$threads" -bm sample -tu ns -foe true -f "$forks" -wi 2 -i 3 -w 500ms -r 600ms -rf json -rff "$out/$name.json" -jvmArgsAppend "-Dratebraid.benchmark.engine=adaptive16 -Dratebraid.recurrent=$([ "$engine" = online ] && echo true || echo false) -Dratebraid.benchmark.workers=4 -Xms512m -Xmx512m" "$@" >"$out/$name.log" 2>&1 || { tail -25 "$out/$name.log"; exit 1; }
 grep -E 'p0.99 ' "$out/$name.log"|tail -18
}
for round in 1 2; do
 order="online adaptive16"
 if [ "$round" = 2 ];then order="adaptive16 online";fi
 for e in $order;do
  run_jmh "$e" 1 '.*MigratingEscrowBenchmark\.rotating$' "$e-rotation-$round" 1
  run_jmh "$e" 1 '.*EscrowAdmissionBenchmark\.integrated$' "$e-uncontended-$round" 1
  run_jmh "$e" 4 '.*EscrowAdmissionBenchmark\.(integrated|integratedMixed)$' "$e-escrow-$round" 1
 done
done
