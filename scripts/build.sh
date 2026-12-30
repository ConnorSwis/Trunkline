#!/usr/bin/env bash
# Builds both production jars (including unit and harness tests):
#   fabric/build/libs/trunkline-fabric-<minecraft>-<version>.jar
#   neoforge/build/libs/trunkline-neoforge-<minecraft>-<version>.jar
# Usage: build.sh [--loader fabric|neoforge] [Gradle arguments]
# Needs JDK 21 and JDK 25 installed (Gradle's daemon uses 25).
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z "${JAVA_HOME:-}" && -x /usr/libexec/java_home ]]; then
    JAVA_HOME="$(/usr/libexec/java_home -v 21)"
    export JAVA_HOME
fi

loader=""
gradle=()
while [[ $# -gt 0 ]]; do
    case "$1" in
        --loader) loader="${2:-}"; shift; [[ $# -gt 0 ]] && shift
                  [[ "$loader" == fabric || "$loader" == neoforge ]] || { echo "--loader needs fabric or neoforge" >&2; exit 2; } ;;
        *) gradle+=("$1"); shift ;;
    esac
done

if [[ -z "$loader" ]]; then
    # compareJars: both jars must hold the same classes and resources.
    tasks=(clean build compareJars)
else
    # Only this loader and what it is made of, so that the other loader's jar stays.
    tasks=()
    for project in core luabridge lua-tests common "$loader"; do tasks+=(":$project:clean"); done
    for project in core luabridge lua-tests common "$loader"; do tasks+=(":$project:build"); done
fi
# ${gradle[@]+...}: macOS's bash 3.2 calls an empty array unset.
exec ./gradlew "${tasks[@]}" ${gradle[@]+"${gradle[@]}"}
