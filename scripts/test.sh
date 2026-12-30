#!/usr/bin/env bash
# Runs every test level for both loaders: the loader-free tests once (core, luabridge, multi-computer harness,
# common and the tests of these scripts), then per loader the jar checks and GameTests, and at the end the two loaders are compared.
# Usage: test.sh [--loader fabric|neoforge] [--no-shared] [Gradle arguments]
#   --no-shared   leave out the loader-free tests (a CI job which ran them already)
# Nothing here writes eula.txt. NeoForge's GameTest server regards the EULA as accepted by itself, so its
# NeoForge's GameTests run only with TRUNKLINE_ACCEPT_EULA=true (you accept https://aka.ms/MinecraftEULA). A failing loader does not stop the other.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -z "${JAVA_HOME:-}" && -x /usr/libexec/java_home ]]; then
    JAVA_HOME="$(/usr/libexec/java_home -v 21)"
    export JAVA_HOME
fi

loaders=(fabric neoforge)
shared=1
gradle=()
while [[ $# -gt 0 ]]; do
    case "$1" in
        --loader) [[ "${2:-}" == fabric || "${2:-}" == neoforge ]] || { echo "--loader needs fabric or neoforge" >&2; exit 2; }
                  loaders=("$2"); shift 2 ;;
        --no-shared) shared=0; shift ;;
        *) gradle+=("$1"); shift ;;
    esac
done
# ${gradle[@]+...}: macOS's bash 3.2 calls an empty array unset.
run_gradle() { ./gradlew "$@" ${gradle[@]+"${gradle[@]}"}; }

failed=()
if [[ $shared == 1 ]]; then
    run_gradle :core:check :luabridge:check :lua-tests:check :common:check \
        || failed+=("loader-free tests")
    python3 -m unittest discover -s scripts/tests -p 'test_*.py' || failed+=("script tests")
fi
# One loader after the other: two game servers at once need too much memory and the same voice chat port.
for loader in "${loaders[@]}"; do
    if [[ $loader == neoforge ]] && [[ ${TRUNKLINE_ACCEPT_EULA:-} != true ]]; then
        echo "TRUNKLINE_ACCEPT_EULA=true is not set; not running the NeoForge GameTests" >&2
        run_gradle ":$loader:check" || failed+=("$loader checks")
        failed+=("$loader GameTests (not run)")
        continue
    fi
    # An old report must not stand in for a run which did not write one.
    rm -f "$loader/build/test-results/gametest/junit.xml"
    run_gradle ":$loader:check" ":$loader:runGametest" || failed+=("$loader")
    python3 scripts/test_reports.py --loader "$loader" || failed+=("$loader GameTest report")
done
if [[ ${#loaders[@]} == 2 ]]; then
    python3 scripts/compare_jars.py || failed+=("jar comparison")
    python3 scripts/test_reports.py || failed+=("GameTest comparison")
fi

if [[ ${#failed[@]} -gt 0 ]]; then
    printf 'FAILED: %s\n' "${failed[@]}" >&2
    exit 1
fi
echo "All tests passed: ${loaders[*]}"
