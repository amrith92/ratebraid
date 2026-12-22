set -eu
bash trial.sh grid 64 331 tag compact quotient dense
for sec in 8 4 2 1;do
 bash trial.sh ns "$sec" 332 tag compact quotient dense
done
