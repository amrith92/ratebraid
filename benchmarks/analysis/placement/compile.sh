set -eu
mkdir -p bench/classes
find engine/core/src/main/java -name '*.java' >sources
java -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -proc:none -cp "$(printf '%s:' bench/lib/*.jar)" -d bench/classes @sources bench/*.java
