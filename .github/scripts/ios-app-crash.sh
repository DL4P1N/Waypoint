#!/usr/bin/env bash
# After a launch of the app on the simulator: prints and keeps what the app wrote down about a failure.
#
#   ios-app-crash.sh <name> [stopped]
#
# Always: Documents/crash.txt (CrashLog in composeApp's iosMain: the Kotlin stack trace of an exception nothing caught,
# or of one the app caught and carried on from), printed, kept as screenshots/crash-<name>.txt and cleared for the
# next launch. With "stopped" (the app isn't running any more), also how far it got (Documents/startup.txt, from
# StartupSteps), the app's stderr (Kotlin/Native's "Uncaught Kotlin exception"), any crash report (.ips), the end of
# the app's log (crash reports only if newer than ./launch-marker, which the caller touches just before each launch), and what RunningBoard, SpringBoard and the rest of the system said about it ending. Run from the
# folder that holds screenshots/, with SIMULATOR and BUNDLE_ID set. Never fails: the caller decides what fails the step.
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
  steps="$data/Documents/startup.txt"
  if [ -n "$data" ] && [ -s "$steps" ]; then
    echo "::group::How far Waypoint got (startup.txt, $name): the last line is the last step"
    cat "$steps"
    echo "::endgroup::"
    echo "::error::Waypoint's last step before it stopped ($name): $(tail -n 1 "$steps")"
    cp "$steps" "screenshots/startup-$name.txt"
  fi

  if [ -s app-stderr.txt ]; then
    echo "::group::Waypoint's stderr ($name)"
    tail -n 300 app-stderr.txt
    echo "::endgroup::"
    cp app-stderr.txt "screenshots/stderr-$name.txt"
  fi

  # A crash report can take a few seconds to be written. The simulator's apps usually write theirs on the Mac, but look
  # in the simulator's own folders too.
  sleep 10
  shared="$(xcrun simctl getenv "$SIMULATOR" SIMULATOR_SHARED_RESOURCES_DIRECTORY 2>/dev/null || true)"
  device="$HOME/Library/Developer/CoreSimulator/Devices/$SIMULATOR/data"
  places=("$HOME/Library/Logs/DiagnosticReports" "$device/Library/Logs")
  if [ -n "$shared" ]; then places+=("$shared/Library/Logs"); fi
  found=0
  while IFS= read -r report; do
    [ -n "$report" ] || continue
    found=1
    echo "::group::Crash report: $report"
    head -c 40000 "$report"
    echo
    echo "::endgroup::"
    cp "$report" screenshots/ 2>/dev/null || true
  done < <(find "${places[@]}" -type f -iname '*waypoint*' -newer launch-marker 2>/dev/null || true)
  if [ "$found" = 0 ]; then
    echo "No Waypoint crash report in DiagnosticReports or the simulator's logs. Files there since the launch:"
    find "${places[@]}" -type f -newer launch-marker 2>/dev/null | head -n 40 || true
  fi

  echo "::group::The end of Waypoint's own log ($name)"
  xcrun simctl spawn "$SIMULATOR" log show --last 3m --style compact --predicate 'process == "Waypoint"' 2>&1 | tail -n 150 || true
  echo "::endgroup::"

  # Why it ended, as the system saw it: RunningBoard, SpringBoard and anything that names the app.
  xcrun simctl spawn "$SIMULATOR" log show --last 3m --style compact \
    --predicate 'process == "runningboardd" OR process == "SpringBoard" OR process == "backboardd" OR subsystem == "com.apple.runningboard" OR eventMessage CONTAINS[c] "waypoint"' \
    > "screenshots/system-log-$name.txt" 2>&1 || true
  echo "::group::System log about Waypoint ending ($name; all of it is system-log-$name.txt in the artifact)"
  grep -iE 'waypoint|terminat|exit|kill|jetsam|watchdog|crash|signal|assertion|invalidat' "screenshots/system-log-$name.txt" | tail -n 250 || true
  echo "::endgroup::"
fi
exit 0
