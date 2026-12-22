set -euo pipefail
mkdir -p tmp/{bin,classes,seed,paired,control} results
javac -cp "$CP" -d "$W/classes" src/*.java
for pair in "control control" "src paired"; do
  set -- $pair
  for name in LifecycleExactTier IndexedOverflow; do
    f="$1/$name.java"
    if [[ $name == LifecycleExactTier ]];then f=base/LifecycleExactTier.java;fi
    sed 's/ThreadLocalRandom.current().nextLong()/Seed.SALTS.nextLong()/g' "$f" > "$W/seed/$name.java"
  done
  javac -cp "$CP" -d "$W/$2" "$W"/seed/*.java bench/Seed.java "$1"/{RatebraidLimiter,PermitLedger,CollisionReserve}.java
done
javac -cp "$W/classes:$CP" -d "$W/bin" bench/{Tag,Study,Size,Trial}.java
echo 'Premain-Class: Size' > tmp/manifest
jar cfm tmp/size.jar tmp/manifest -C tmp/bin Size.class
mkdir -p "$W/opt" "$W/fallback"
sed 's/withRetryAwareTagIndex(/withOptimizedRetryAwareTagIndex(/' bench/Tag.java > "$W/Tag.java"
javac -cp "$W/bin:$W/classes:$CP" -d "$W/opt" "$W/Tag.java"
javac -cp "$W/bin:$W/classes:$CP" -d "$W/bin" bench/Matched.java
javac -cp "$CP" -d "$W/fallback" stress/*.java
