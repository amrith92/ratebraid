#!/bin/bash
set -eu
name=$(IFS=-;echo "$*")
test ! -s data/$name.csv || exit 0
cp="${CLASSES:-classes}:lib/*"
if [[ $1 == rb ]];then cp="lib/*:classes";fi
java -ea -XX:-UsePerfData -XX:+UseSerialGC -XX:TLABSize=2048 -XX:-ResizeTLAB -Xms160m -Xmx5500m -Xmn64m -cp "$cp" Frontier "$@" >log/$name.tmp 2>log/$name.log
mv log/$name.tmp data/$name.csv
tail -1 data/$name.csv
