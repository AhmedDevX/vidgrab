#!/usr/bin/env bash
# Real screenshots of the selection panel, one per theme, taken on the emulator.
#
# Why this exists: the JVM render class never produced an image on a runner (its test task sat for an hour with no
# output), and an assertion is not a picture. This drives the installed app the way a person does, with uiautomator to
# find each control by its own text, and takes a real screencap. What it produces is a phone's own rendering of the
# panel, which is stronger evidence than anything drawn on the JVM.
#
# It is deliberately forgiving: every step is best-effort, it never exits non-zero, and it writes what it did to
# emulator-screens.log. The launch verdict belongs to emulator-smoke.sh, and this must not be able to change it.
#
# First attempt learned two things the hard way: the runner has no ffmpeg for the test clip (screenrecord on the device
# makes one instead), and a single uiautomator dump straight after launch comes back empty often enough that every
# lookup has to retry.

set -u
PKG="com.vidgrab.app"
ACTIVITY="$PKG/.MainActivity"
OUT="emulator-screens.log"
SHOTS="screenshots"
mkdir -p "$SHOTS"
: > "$OUT"

say() { echo "$@" | tee -a "$OUT"; }

# The centre of the first node whose text matches, as "x y". Retries: an empty dump right after a page change is common.
find_text() {
  local want="$1" attempt xy
  for attempt in 1 2 3 4; do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
    adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1 || true
    xy="$(python3 - "$want" <<'PY'
import re, sys
want = sys.argv[1].lower()
try:
    xml = open('/tmp/ui.xml', encoding='utf-8', errors='replace').read()
except Exception:
    sys.exit(0)
for m in re.finditer(r'<node[^>]*>', xml):
    tag = m.group(0)
    t = re.search(r'text="([^"]*)"', tag)
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
    if not t or not b:
        continue
    if want in t.group(1).lower():
        x1, y1, x2, y2 = map(int, b.groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
PY
)"
    if [ -n "$xy" ]; then echo "$xy"; return 0; fi
    sleep 2
  done
  return 0
}

tap_text() {
  local xy
  xy="$(find_text "$1")"
  if [ -z "$xy" ]; then say "  could not find \"$1\""; return 1; fi
  say "  tapping \"$1\" at $xy"
  adb shell input tap $xy >/dev/null 2>&1
  sleep 3
  return 0
}

shot() {
  adb exec-out screencap -p > "$SHOTS/$1.png" 2>/dev/null || true
  say "  wrote $SHOTS/$1.png ($(stat -c %s "$SHOTS/$1.png" 2>/dev/null || echo 0) bytes)"
}

# A real video, made on the device: the runner has no ffmpeg, and this is a real recording either way.
say "recording a short clip on the device"
adb shell mkdir -p /sdcard/Download/VidGrab >/dev/null 2>&1 || true
adb shell screenrecord --time-limit 2 --size 320x240 /sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || say "  screenrecord failed"
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || true
adb shell ls -l /sdcard/Download/VidGrab/ 2>&1 | tee -a "$OUT" || true
sleep 3

for theme in Dark Light Glass "Sky blue" "Pure black" ; do
  tag="$(echo "$theme" | tr 'A-Z ' 'a-z_')"
  say "--- theme: $theme"
  # Fresh start every round: a page left open by the last round is how the first attempt photographed the wrong screen.
  adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
  sleep 2
  adb shell am start -W -n "$ACTIVITY" >/dev/null 2>&1 || true
  sleep 12
  tap_text "More" || true
  tap_text "Settings" || true
  if tap_text "Theme"; then tap_text "$theme" || true; fi
  adb shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
  sleep 2
  tap_text "Player" || true
  tap_text "Videos" || true
  sleep 2
  xy="$(find_text "clip")"
  if [ -n "$xy" ]; then
    say "  holding the row at $xy"
    adb shell input swipe $xy $xy 1200 >/dev/null 2>&1 || true
    sleep 4
    if [ -n "$(find_text "Cancel")" ]; then
      say "  the panel is open (Cancel is on screen)"
      shot "panel_$tag"
    else
      say "  the hold did not open the panel; keeping the page as it is"
      shot "page_$tag"
    fi
  else
    say "  no file row found for $tag"
    shot "page_$tag"
  fi
done

say "done"
exit 0
