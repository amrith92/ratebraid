#!/bin/bash
set -eu
source setup
opts=(-Xmx450m -XX:-UsePerfData -XX:+UseSerialGC -Dratebraid.packedTicks=0 -Dratebraid.exactSlots=65536 -Dratebraid.conservationReplay=true -cp "$CP")
java "${opts[@]}" io.ratebraid.core.TrafficShapeExperiment --full "$D/traffic.csv" > "$D/traffic.log" 2>&1
java "${opts[@]}" io.ratebraid.core.AdmissionLaneExperiment "$D/lanes.csv" > "$D/lanes.log" 2>&1
