#!/usr/bin/env bash
# After a launch of the app on the simulator: prints and keeps what the app wrote down about a failure.
#
#   ios-app-crash.sh <name> [stopped]
#
# Always: Documents/crash.txt (CrashLog in composeApp's iosMain: the Kotlin stack trace of an exception nothing caught,
# or of one the app caught and carried on from), printed, kept as screenshots/crash-<name>.txt and cleared for the
# next launch. With "stopped" (the app isn't running any more), also the app's stderr (Kotlin/Native's "Uncaught Kotlin
# exception"), the newest crash report (.ips) and the end of the app's log. Run from the folder that holds
# screenshots/, with SIMULATOR and BUNDLE_ID set. Never fails: the caller decides what fails the step.
set -uo pipefail

name="${1:-launch}"
stopped="${2:-}"
mkdir -p screenshots

data="$(xcrun simctl get_app_container "$SIMULATOR" "$BUNDLE_ID" data 2>/dev/null || true)"
crash="$data/Documents/crash.txt"
if [ -n "$data" ] && [ -s "$crash" ]; then
  echo "::group::Waypoint's crash.txt after $name"
  cat "$crash"
  echo "::endgroup::"
  echo "::error::Waypoint wrote down a failure after launching for $name: see crash-$name.txt in the screenshots artifact."
  cp "$crash" "screenshots/crash-$name.txt"
  rm -f "$crash"
fi

if [ -n "$stopped" ]; then
  if [ -s app-stderr.txt ]; then
    echo "::group::Waypoint's stderr ($name)"
    tail -n 300 app-stderr.txt
    echo "::endgroup::"
    cp app-stderr.txt "screenshots/stderr-$name.txt"
  fi

  report="$(ls -t "$HOME"/Library/Logs/DiagnosticReports/Waypoint* 2>/dev/null | head -n 1 || true)"
  if [ -n "$report" ]; then
    echo "::group::Newest crash report: $report"
    head -c 40000 "$report"
    echo
    echo "::endgroup::"
    cp "$report" screenshots/ 2>/dev/null || true
  else
    echo "No Waypoint crash report in ~/Library/Logs/DiagnosticReports."
  fi

  echo "::group::The end of Waypoint's log ($name)"
  xcrun simctl spawn "$SIMULATOR" log show --last 2m --style compact --predicate 'process == "Waypoint"' 2>&1 | tail -n 150 || true
  echo "::endgroup::"
fi
exit 0
