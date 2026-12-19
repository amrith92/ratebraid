set -eu
mkdir -p ablate
sed '/[.]hintRow(/d; /[.]hintHeader(/d' ../engine/core/src/main/java/io/ratebraid/core/OwnedAdmission.java >ablate/OwnedAdmission.java
java -m jdk.compiler/com.sun.tools.javac.Main -cp classes -d ablate ablate/OwnedAdmission.java
java -ea -XX:+UseSerialGC -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -XX:-UsePerfData -Xmx2800m -Xmn64m -cp 'ablate:classes:lib/*' Ready >../results/nohint.csv 2>../results/nohint.log
