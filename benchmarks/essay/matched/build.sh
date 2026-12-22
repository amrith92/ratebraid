set -eu
mkdir -p bin
java -XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -cp bin:core.jar:yaml.jar -d bin src/*.java
python3 - <<'PY'
import zipfile
with zipfile.ZipFile('size.jar','w') as z:
 z.writestr('META-INF/MANIFEST.MF','Premain-Class: Size\n\n')
 z.write('bin/Size.class','Size.class')
PY
java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -cp bin:core.jar:yaml.jar -d compact compact/IndexedOverflow.java
