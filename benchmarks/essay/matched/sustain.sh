set -eu
mkdir -p extended
java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -cp bin:core.jar:yaml.jar -d long long/Mix.java
for t in 8 4;do bash long/trial.sh ns "$t" 333 tag compact quotient dense;done
