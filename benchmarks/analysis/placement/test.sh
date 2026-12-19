#!/bin/bash
set -eu
source setup
compile
(cd engine/api; java -ea -Xmx320m -XX:-UsePerfData -cp "$CP" org.junit.platform.console.ConsoleLauncher execute --scan-classpath --include-package io.ratebraid --details=summary --disable-ansi-colors >"$D/tests.log" 2>&1)
