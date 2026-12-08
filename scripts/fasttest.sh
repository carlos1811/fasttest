#!/usr/bin/env bash
# FastTest launcher (Unix) — dist/fasttest.jar (plugin) o target/*.jar (dev)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAR=""
if [[ -f "$ROOT/dist/fasttest.jar" ]]; then
  JAR="$ROOT/dist/fasttest.jar"
elif ls "$ROOT"/target/fasttest-*.jar >/dev/null 2>&1; then
  JAR="$(ls -1 "$ROOT"/target/fasttest-*.jar | sort -V | tail -n 1)"
fi
if [[ -z "$JAR" || ! -f "$JAR" ]]; then
  echo "error: no se encontró dist/fasttest.jar ni target/fasttest-*.jar" >&2
  echo "Compila: mvn -q -f \"$ROOT/pom.xml\" package" >&2
  exit 1
fi
if [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/java" ]]; then
  exec "$JAVA_HOME/bin/java" -jar "$JAR" "$@"
fi
exec java -jar "$JAR" "$@"
