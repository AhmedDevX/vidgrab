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
set -u

APK="${1:-emulator-apk/app-x86_64.apk}"
PKG="com.vidgrab.app"
ACTIVITY="$PKG/.MainActivity"

echo "installing $APK"
adb install -r "$APK" || { echo "::error::the APK did not install"; exit 1; }

adb logcat -c
echo "starting $ACTIVITY"
adb shell am start -W -n "$ACTIVITY" || true

# Long enough for the first frame, the engine warm-up thread and the first page builds.
sleep 25

PID="$(adb shell pidof "$PKG" | tr -d '\r' || true)"
if [ -z "$PID" ]; then
  echo "::error::the app process is not running 25 seconds after launch"
  adb logcat -d -v brief | tail -300
  exit 1
fi

if adb logcat -d | grep -E "FATAL EXCEPTION|E AndroidRuntime.*com\.vidgrab\.app"; then
  echo "::error::a crash from $PKG appeared in logcat"
  adb logcat -d -v brief | tail -300
  exit 1
fi

echo "app is alive 25 seconds after launch, pid $PID"
adb shell dumpsys activity activities | grep -i "mResumedActivity" || true
echo "no crash from $PKG in logcat"
