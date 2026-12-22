set -euo pipefail
export W="$PWD/tmp"
here=$PWD
cd ../admission
test "$(git rev-parse HEAD)" = "d79ea3dd0ab136729679fae6cf5a0476b68d01cb"
bash fetch.sh
bash build.sh full
mkdir -p "$W/adapt/bench"
sed 's/withRetryAwareTagIndex(/withOptimizedRetryAwareTagIndex(/' Ratebraid.java > "$W/adapt/bench/Ratebraid.java"
javac -cp "$W/paired:out/classes" -d "$W/adapt" "$W/adapt/bench/Ratebraid.java"
javac -cp out/classes -d out/classes "$here/twitter/Check.java"
data=$here/results
lscpu > "$data/host.txt"
java -version 2>>"$data/host.txt"
sha256sum -c twitter.sha256 > "$data/checks.txt"
ids=(cluster001 cluster002 cluster003 cluster006)
python3 "$here/twitter/check_input.py" "${ids[@]}" > "$data/digests.txt"
java -cp out/classes bench.Check "${ids[@]}" >out/java.txt
diff -u "$data/digests.txt" out/java.txt
java -cp 'out/classes:out/lib/*' bench.Tests exact dense bucket ratebraid
java -cp "$W/adapt:$W/paired:$W/fallback:out/classes:out/lib/*" bench.Tests ratebraid
sed 's@-cp "out/classes@-cp "${OVERLAY}:out/classes@' run.sh > out/study.sh
grep -Fq 'OVERLAY' out/study.sh
export JAVA_TOOL_OPTIONS=""
for profile in primary tight mixed;do
   for id in "${ids[@]}";do
      profileArgs=''
      if [[ $profile == tight ]];then profileArgs='-Dservice=500 -Dburst=50 -Dtenant=1 -DtenantBurst=1';fi
      if [[ $profile == mixed ]];then
        case $id in
           cluster001) rate=1000;; cluster002) rate=320;; cluster003) rate=400;; cluster006) rate=1250;;
        esac
        profileArgs="-Dservice=$rate -Dburst=$((rate/10)) -Dtenant=8 -DtenantBurst=2"
      fi
      echo "$profile $id"
      JAVA_TOOL_OPTIONS="$profileArgs" OVERLAY=out/classes bash out/study.sh logical "$id" exact,dense,bucket > "$data/$profile-$id-ref.csv"
      for s in 17 43 103;do
         arms=(control optimized)
         if [[ $s == 43 ]];then arms=(optimized control);fi
         for arm in "${arms[@]}";do
           layer="$W/control"
           if [[ $arm == optimized ]];then layer="$W/adapt:$W/paired";fi
           JAVA_TOOL_OPTIONS="$profileArgs -Dsalt=$s" OVERLAY="$W/fallback:$layer" bash out/study.sh logical "$id" ratebraid >"$data/$profile-$id-$s-$arm.csv"
         done
      done
   done
done
for s in 17 43;do
 arms=(control optimized)
 if [[ $s == 43 ]];then arms=(optimized control);fi
 for arm in "${arms[@]}";do
    layer="$W/control"
    if [[ $arm == optimized ]];then layer="$W/adapt:$W/paired";fi
    echo "paced $arm $s"
    JAVA_TOOL_OPTIONS="-Dsalt=$s" OVERLAY="$W/fallback:$layer" bash out/study.sh paced cluster006 ratebraid >"$data/pace-cluster006-$s-$arm.csv"
 done
done
