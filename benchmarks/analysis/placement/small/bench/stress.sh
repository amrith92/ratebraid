set -eu
mkdir -p rolling
for w in 1 4 8;do
 for hold in true false;do
   java -ea -Xmx160m -XX:-UsePerfData -cp 'classes:lib/*' Rolling 112000 "$w" true 0 "$hold" >rolling/0-$hold-112000-$w-true.csv
 done
done
python3 roll2.py
java -ea -Xmx128m -cp 'classes:lib/*' Cadence history12 >cadence.csv
java -ea -Xmx128m -cp 'classes:lib/*' Precision >precision.csv
