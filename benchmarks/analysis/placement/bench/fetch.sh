#!/bin/bash
set -eu
mkdir -p lib
for artifact in \
  org/junit/platform/junit-platform-console-standalone/1.10.2/junit-platform-console-standalone-1.10.2.jar \
  org/assertj/assertj-core/3.25.3/assertj-core-3.25.3.jar \
  com/bucket4j/bucket4j_jdk17-core/8.14.0/bucket4j_jdk17-core-8.14.0.jar \
  com/github/ben-manes/caffeine/caffeine/3.2.2/caffeine-3.2.2.jar \
  io/github/amrith92/ratebraid-core/1.0.0/ratebraid-core-1.0.0.jar \
  com/fasterxml/jackson/core/jackson-{annotations,core,databind}/2.16.1/placeholder \
  org/slf4j/slf4j-api/2.0.12/slf4j-api-2.0.12.jar org/yaml/snakeyaml/2.2/snakeyaml-2.2.jar; do
  if [[ "$artifact" == */placeholder ]];then
    dir=${artifact%/2.16.1/*}
    artifact="${artifact%/*}/${dir##*/}-2.16.1.jar"
  fi
  test -f "lib/${artifact##*/}" || curl -fsSL --retry 2 "https://repo.maven.apache.org/maven2/$artifact" -o "lib/${artifact##*/}"
done
sha256sum -c dependencies.sha256
