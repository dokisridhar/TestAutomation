#!/usr/bin/env sh
# Starts the local GUI (opens in your browser). Close the terminal window or press Ctrl+C to stop it.
cd "$(dirname "$0")/.." || exit 1
. ./scripts/lib/select-java.sh
ta_select_java
./mvnw -q test-compile dependency:build-classpath -Dmdep.outputFile=target/ui.cp || exit 1
JAVA_BIN=java
[ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ] && JAVA_BIN="$JAVA_HOME/bin/java"
exec "$JAVA_BIN" -Dlogback.configurationFile=src/main/resources/ui/logback-ui.xml \
  -cp "target/classes:target/test-classes:$(cat target/ui.cp)" com.centroid.testautomation.ui.UiMain "$@"
