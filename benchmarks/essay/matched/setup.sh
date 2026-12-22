#!/usr/bin/env bash
set -eu
pin=7c41230c3e8ca22dc1bfba4024445828a98ca895
if [ ! -d ratebraid ]; then
  git clone --quiet --no-checkout --filter=blob:none https://github.com/amrith92/ratebraid.git ratebraid
  git -C ratebraid checkout --quiet --detach "$pin"
fi
test "$(git -C ratebraid rev-parse HEAD)" = "$pin"
test -z "$(git -C ratebraid status --porcelain --untracked-files=no)"
cat >capture.gradle <<'GRADLE'
gradle.projectsEvaluated {
  def module = gradle.rootProject.project(':core')
  gradle.rootProject.tasks.register('copyStudyJars', Copy) {
    dependsOn module.tasks.named('jar')
    from(module.tasks.named('jar')) { rename { 'core.jar' } }
    from(module.configurations.runtimeClasspath) {
      include 'snakeyaml-*.jar'
      rename { 'yaml.jar' }
    }
    into System.getenv('STUDY_HOME')
  }
}
GRADLE
export STUDY_HOME="$PWD"
(cd ratebraid && bash gradlew --no-daemon -I ../capture.gradle copyStudyJars)
test -f core.jar && test -f yaml.jar
bash build.sh
