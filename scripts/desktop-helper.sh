#!/usr/bin/env bash
# Desktop helper CLI for agents and people: screenshot, crop, find, click, type, key, info.
# Usage: scripts/desktop-helper.sh <command> [options]    (run "scripts/desktop-helper.sh help")
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [[ ! -d target/lib || ! -d target/classes || -n "$(find src pom.xml -newer target/classes -type f -print -quit)" ]]; then
  ./mvnw -q -B -DskipTests test-compile >&2
  touch target/classes
fi

JAVA_BIN="java"
if [[ -n "${JAVA_HOME:-}" ]]; then
  JAVA_BIN="$JAVA_HOME/bin/java"
fi

exec "$JAVA_BIN" -cp "target/classes:target/test-classes:target/lib/*" \
  com.centroid.testautomation.core.forms.DesktopAgentHelper "$@"
