#!/usr/bin/env bash
# Deliberately offline by default. Does not build or publish an APK.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

usage() {
    echo "Usage: bash scripts/run_takimi_tests.sh [--online] [--fresh] [--profile|--configuration-cache] full"
    echo "       bash scripts/run_takimi_tests.sh [--online] [--fresh] [--profile|--configuration-cache] {app|domain|common} [test-class-pattern ...]"
    echo "full: all three JVM test modules plus SQLite restore integrity."
    echo "Scoped results are not release verification. Gradle daemon is reused."
    echo "--fresh: rerun selected JVM test tasks, keeping compilation/dependency caching."
}

network=(--offline)
experiment=()
fresh=()
while [[ "$#" -gt 0 ]]; do
    case "$1" in
        --online) network=() ;;
        --fresh) fresh=(--rerun) ;;
        --profile|--configuration-cache)
            if (( ${#experiment[@]} != 0 )); then usage >&2; exit 2; fi
            experiment=("$1")
            ;;
        *) break ;;
    esac
    shift
done
if [[ "${1:-}" == --help || "$#" == 0 ]]; then
    usage
    exit 0
fi

scope="$1"
shift
case "$scope" in
    full)
        if (( $# != 0 )); then usage >&2; exit 2; fi
        python3 scripts/test_database_restore_sql.py -v
        exec ./gradlew :domain:testDebugUnitTest "${fresh[@]}" :core:common:testDebugUnitTest "${fresh[@]}" :app:testDebugUnitTest "${fresh[@]}" --continue --daemon -PtakimisuStableTestBuildTime=true "${network[@]}" "${experiment[@]}"
        ;;
    app) task=:app:testDebugUnitTest ;;
    domain) task=:domain:testDebugUnitTest ;;
    common) task=:core:common:testDebugUnitTest ;;
    *) usage >&2; exit 2 ;;
esac

filters=()
for pattern in "$@"; do
    if [[ -z "$pattern" || "$pattern" == -* ]]; then usage >&2; exit 2; fi
    filters+=(--tests "$pattern")
done
exec ./gradlew "$task" "${fresh[@]}" "${filters[@]}" --daemon -PtakimisuStableTestBuildTime=true "${network[@]}" "${experiment[@]}"
