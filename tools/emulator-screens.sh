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

set -u
PKG="com.vidgrab.app"
ACTIVITY="$PKG/.MainActivity"
OUT="emulator-screens.log"
SHOTS="screenshots"
mkdir -p "$SHOTS"
: > "$OUT"

say() { echo "$@" | tee -a "$OUT"; }

# The centre of the first node whose text matches, as "x y". Empty when nothing matches.
find_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || return 0
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1 || return 0
  python3 - "$1" <<'PY'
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
}

tap_text() {
  local xy
  xy="$(find_text "$1")"
  if [ -z "$xy" ]; then say "  could not find \"$1\" on screen"; return 1; fi
  say "  tapping \"$1\" at $xy"
  adb shell input tap $xy >/dev/null 2>&1
  sleep 2
  return 0
}

shot() {
  adb exec-out screencap -p > "$SHOTS/$1.png" 2>/dev/null || true
  say "  wrote $SHOTS/$1.png ($(stat -c %s "$SHOTS/$1.png" 2>/dev/null || echo 0) bytes)"
}

# A real video in the library: the Downloads list shows only files the app itself downloaded, but the Player/Library
# lists what MediaStore knows, which is what a selection is made from here.
say "making a one second clip for the list"
ffmpeg -y -f lavfi -i "testsrc=duration=1:size=320x240:rate=10" -pix_fmt yuv420p /tmp/clip.mp4 >/dev/null 2>&1 || say "  ffmpeg failed"
adb shell mkdir -p /sdcard/Download/VidGrab >/dev/null 2>&1 || true
adb push /tmp/clip.mp4 /sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || say "  push failed"
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || true
sleep 3

adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
say "starting $ACTIVITY"
adb shell am start -W -n "$ACTIVITY" >/dev/null 2>&1 || true
sleep 8

for theme in Dark Light Glass "Sky blue" "Pure black" ; do
  tag="$(echo "$theme" | tr 'A-Z ' 'a-z_')"
  say "--- theme: $theme"
  # Settings lives behind the More tab, then the Theme row, then the theme's own label.
  tap_text "More" || true
  tap_text "Settings" || true
  if tap_text "Theme"; then
    if tap_text "$theme"; then
      say "  theme set to $theme"
    fi
  fi
  # Back to the file list and open the selection panel by holding a row.
  tap_text "Player" || true
  tap_text "Videos" || true
  sleep 2
  tap_text "clips" >/dev/null 2>&1 || true
  xy="$(find_text "clip")"
  if [ -n "$xy" ]; then
    say "  holding the row at $xy"
    adb shell input swipe $xy $xy 1200 >/dev/null 2>&1 || true
    sleep 3
    shot "panel_$tag"
  else
    say "  no file row found for $tag; screenshot of the page as it is"
    shot "page_$tag"
  fi
  adb shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
  sleep 1
done

say "done"
exit 0
