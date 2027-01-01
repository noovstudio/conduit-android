#!/usr/bin/env bash
# The emulator of noov-emulator.yml.
#   phone.sh install           a clean install of the app to start from
#   phone.sh walk COMMAND...   runs it; only when Android's own dialog was in the way (exit 75,
#                              dialog.py) this one phone restarts and it runs again, twice at most
#   phone.sh again COMMAND...  the same, but keeps the app and its sign-in
set -euo pipefail

ready() { timeout 400 adb wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done'; }

install() {
  adb uninstall "$PACKAGE" >/dev/null 2>&1 || true
  if [ -d older ]; then adb install -r older/*.apk; else adb install -r apk/*.apk; fi
  adb shell dumpsys package "$PACKAGE" | grep -m1 versionName
}

MODE=$1
shift
if [ "$MODE" = install ]; then ready; install; exit; fi
for TRY in 1 2 3; do
  CODE=0
  "$@" || CODE=$?
  if [ "$CODE" != 75 ] || [ "$TRY" = 3 ]; then exit "$CODE"; fi
  echo "::warning::Android's own dialog was in the way: this phone restarts, try $((TRY + 1)) of 3"
  adb reboot
  sleep 10
  ready
  adb shell 'svc wifi enable; svc data enable; wm density reset'
  if [ "$MODE" = walk ]; then install; fi
done
