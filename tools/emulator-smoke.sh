#!/usr/bin/env bash
# Launch smoke test for the APK this run built.
#
# 1.6.18-test installed and closed on launch: activity_main.xml named a custom view whose class had no
# (Context, AttributeSet) constructor, so the layout inflater threw inside setContentView. No compile and no JVM test
# saw it. This installs the APK on a real Android image, starts the activity, and fails on a crash in the first
# seconds, so that class of build cannot be called verified again.
#
# The workflow runs this as one command because the emulator action executes each line of its script separately, and a
# multi-line if/then/fi cannot survive that.
#
# Everything it sees is written to emulator-smoke.log, which the workflow stores as an artifact even when the job
# fails, so a red run can be read instead of guessed at.
set -u

APK="${1:-emulator-apk/app-x86_64.apk}"
PKG="com.vidgrab.app"
ACTIVITY="$PKG/.MainActivity"
OUT="emulator-smoke.log"
: > "$OUT"

say() { echo "$@" | tee -a "$OUT"; }

say "installing $APK"
if ! adb install -r "$APK" 2>&1 | tee -a "$OUT"; then
  say "::error::the APK did not install"
  exit 1
fi

adb logcat -c
say "starting $ACTIVITY"
adb shell am start -W -n "$ACTIVITY" 2>&1 | tee -a "$OUT" || true

# Long enough for the first frame, the engine warm-up thread and the first page builds.
sleep 25

# ps rather than pidof: pidof is not on every image, and an empty pidof would read as a dead app.
ALIVE="$(adb shell ps -A 2>/dev/null | grep -c "$PKG" | tr -d '\r' || true)"
say "processes matching $PKG after 25 s: $ALIVE"

say "--- logcat, the app and the runtime only"
adb logcat -d 2>/dev/null | grep -E "vidgrab|AndroidRuntime|ActivityManager.*$PKG|FATAL" | tail -200 | tee -a "$OUT" || true

say "--- crash buffer"
adb logcat -d -b crash 2>/dev/null | tail -100 | tee -a "$OUT" || true

say "--- dropbox entries for this package"
adb shell dumpsys dropbox --print 2>/dev/null | grep -A40 -i "$PKG" | head -120 | tee -a "$OUT" || true

if [ "$ALIVE" -eq 0 ]; then
  say "::error::the app process is not running 25 seconds after launch"
  exit 1
fi

if adb logcat -d 2>/dev/null | grep -E "FATAL EXCEPTION|E AndroidRuntime.*com\.vidgrab\.app"; then
  say "::error::a crash from $PKG appeared in logcat"
  exit 1
fi

say "app is alive 25 seconds after launch"
adb shell dumpsys activity activities 2>/dev/null | grep -i "mResumedActivity" | tee -a "$OUT" || true
say "no crash from $PKG in logcat"
