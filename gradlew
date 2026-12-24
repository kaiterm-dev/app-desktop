#!/usr/bin/env bash

set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "$0")" && pwd)"

is_java_25() {
  [[ -n "$1" && -x "$1/bin/java" ]] || return 1
  local version
  version="$("$1/bin/java" -version 2>&1)"
  grep -Eq 'version "25([."]|$)' <<<"$version"
}

java_home_25="${JAVA_HOME:-}"
if ! is_java_25 "$java_home_25"; then
  java_home_25=""
  while IFS= read -r java; do
    candidate="$(dirname "$(dirname "$java")")"
    if is_java_25 "$candidate"; then
      java_home_25="$candidate"
      break
    fi
  done < <(find "${GRADLE_USER_HOME:-$HOME/.gradle}/jdks" /Library/Java/JavaVirtualMachines /usr/lib/jvm \
    \( -type f -o -type l \) \( -name java -o -name java.exe \) 2>/dev/null)
fi

if [[ -z "$java_home_25" ]]; then
  echo "Java 25 is required. Set JAVA_HOME to a Java 25 JDK or let Gradle provision one first." >&2
  exit 1
fi

export JAVA_HOME="$java_home_25"
export PATH="$JAVA_HOME/bin:$PATH"

exec "$SCRIPT_DIR/../shared-library/gradlew" -p "$SCRIPT_DIR" "$@"
