#!/usr/bin/env bash
# Runs one Gradle test task and retries when Robolectric's runtime jar could not be downloaded.
# MavenArtifactFetcher IOException is a known transient on fresh CI runners and otherwise fails
# every Robolectric test class in the task. One retry was not enough: when the first attempt lost
# the download, the retry hit the same IOException. Allow three attempts with a short backoff.
set -uo pipefail

task="${1:?usage: run_tests.sh <gradle test task> [extra gradle args...]}"
shift
max_attempts=3
attempt=0

while :; do
  attempt=$((attempt + 1))
  log="$(mktemp)"
  ./gradlew "$task" "$@" --stacktrace --no-configuration-cache 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}

  if [ "$status" -eq 0 ]; then
    rm -f "$log"
    exit 0
  fi

  if ! grep -qE 'MavenArtifactFetcher|android-all|Could not (download|GET)' "$log"; then
    rm -f "$log"
    exit "$status"
  fi

  if [ "$attempt" -ge "$max_attempts" ]; then
    echo "::error::$task failed after $attempt attempts with a Robolectric dependency download error"
    rm -f "$log"
    exit "$status"
  fi

  echo "::warning::Retrying $task after a Robolectric dependency download failure (attempt $attempt/$max_attempts)"
  rm -f "$log"
  sleep 15
done
