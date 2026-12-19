set -eu
cd bench
cp -r ../../bench/classes .
ln -s "$(realpath ../../bench/lib)" lib
ln -s "$(realpath ../../bench/prior)" prior
mkdir -p data log
java -m jdk.compiler/com.sun.tools.javac.Main -cp "classes:$(printf '%s:' lib/*.jar)" -d classes *.java
