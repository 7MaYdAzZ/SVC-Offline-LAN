#!/bin/sh
# Offline check of the platform-independent core. Needs a JDK plus gson, junit4 and hamcrest jars:
#   ./run-core-tests.sh /path/to/gson.jar:/path/to/junit.jar:/path/to/hamcrest.jar
set -e
cd "$(dirname "$0")"
out=$(mktemp -d)
javac --release 21 -Xlint:all -d "$out" -cp "$1" src/main/java/dev/svclan/core/*.java src/test/java/dev/svclan/core/*.java
java -cp "$out:$1" org.junit.runner.JUnitCore dev.svclan.core.CoreTest dev.svclan.core.LanSessionTest
rm -rf "$out"
