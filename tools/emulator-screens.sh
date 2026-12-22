#!/usr/bin/env bash
# Real screenshots of the selection panel, one per theme, taken on the emulator.
#
# Why this exists: the JVM render class never produced an image on a runner (its test task sat for an hour with no
# output), and an assertion is not a picture. This drives the installed app the way a person does, with uiautomator to
# find each control by its own label, and takes a real screencap.
#
# Everything here is best-effort: it never exits non-zero, and it writes what it did to emulator-screens.log. The launch
# verdict belongs to emulator-smoke.sh, and this must not be able to change it.
#
# What the earlier runs taught, all of it in here now:
#   - the runner has no ffmpeg: the clip is recorded on the device with screenrecord;
#   - a file on disk is not in the app's list: the list is a MediaStore query for Download/VidGrab, and on Android 11 the
#     app only sees rows it owns. The run before this one proved it: the page listed wagha-dhikr.txt, a file the app
#     wrote itself, and nothing else. The way in is the app's own switch that lists the phone's media;
#   - a dialog ("Offline translation") is up at launch and after some taps, and it swallows every lookup under it;
#   - uiautomator exposes some controls by content-desc, a substring can match a container spanning the screen, and the
#     bottom bar repeats page names, so the Downloads ROW inside Settings has to be told apart from the Downloads TAB;
#   - the theme lives under Look and language, and Back from Settings lands on the launcher.

set -u
PKG="com.vidgrab.app"
ACTIVITY="$PKG/.MainActivity"
OUT="emulator-screens.log"
SHOTS="screenshots"
mkdir -p "$SHOTS"
: > "$OUT"

say() { echo "$@" | tee -a "$OUT"; }

dump_ui() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1 || true
}

# Every label on screen, for the log: when a tap misses, this says what was there to tap.
list_labels() {
  dump_ui
  python3 - <<'PYLIST' 2>/dev/null | head -20 | tee -a "$OUT"
import re
try:
    xml = open('/tmp/ui.xml', encoding='utf-8', errors='replace').read()
except Exception:
    raise SystemExit
seen = []
for m in re.finditer(r'<node[^>]*>', xml):
    tag = m.group(0)
    vals = []
    for attr in ('text', 'content-desc'):
        r = re.search(attr + r'="([^"]*)"', tag)
        if r and r.group(1).strip():
            vals.append(r.group(1).strip())
    if vals:
        seen.append(' | '.join(vals))
print('  labels: ' + ' ; '.join(dict.fromkeys(seen)))
PYLIST
}

# The centre of the smallest node whose text or content-desc contains [want], as "x y". [max_y] limits it to nodes whose
# centre is above that line, which is how the Downloads ROW inside Settings is told apart from the Downloads TAB.
find_label() {
  local want="$1" max_y="${2:-99999}" attempt xy
  for attempt in 1 2 3; do
    dump_ui
    xy="$(python3 - "$want" "$max_y" <<'PYFIND'
import re, sys
want, max_y = sys.argv[1].lower(), int(sys.argv[2])
try:
    xml = open('/tmp/ui.xml', encoding='utf-8', errors='replace').read()
except Exception:
    sys.exit(0)
best = None
for m in re.finditer(r'<node[^>]*>', xml):
    tag = m.group(0)
    labels = []
    for attr in ('text', 'content-desc'):
        r = re.search(attr + r'="([^"]*)"', tag)
        if r and r.group(1).strip():
            labels.append(r.group(1).strip().lower())
    if not any(want in l for l in labels):
        continue
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
    if not b:
        continue
    x1, y1, x2, y2 = map(int, b.groups())
    cy = (y1 + y2) // 2
    if cy >= max_y:
        continue
    area = max(1, (x2 - x1) * (y2 - y1))
    if best is None or area < best[0]:
        best = (area, (x1 + x2) // 2, cy)
if best:
    print(best[1], best[2])
PYFIND
)"
    if [ -n "$xy" ]; then echo "$xy"; return 0; fi
    sleep 2
  done
  return 0
}

# Settings pages scroll, and a row below the fold is not in the dump at all. Swipe up and look again.
scroll_tap() {
  local label="$1" i xy
  for i in 1 2 3 4 5 6; do
    xy="$(find_label "$label")"
    if [ -n "$xy" ]; then
      say "  tapping \"$label\" at $xy"
      adb shell input tap $xy >/dev/null 2>&1
      sleep 3
      return 0
    fi
    say "  \"$label\" is not on screen; scrolling down"
    adb shell input swipe 160 460 160 200 300 >/dev/null 2>&1 || true
    sleep 2
  done
  say "  could not find \"$label\" even after scrolling"
  return 1
}

tap_label() {
  local xy
  xy="$(find_label "$1")"
  if [ -z "$xy" ]; then say "  could not find \"$1\""; return 1; fi
  say "  tapping \"$1\" at $xy"
  adb shell input tap $xy >/dev/null 2>&1
  sleep 3
  return 0
}

tap_label_above() {
  local xy
  xy="$(find_label "$1" "$2")"
  if [ -z "$xy" ]; then say "  could not find \"$1\" above y=$2"; return 1; fi
  say "  tapping \"$1\" (above the bar) at $xy"
  adb shell input tap $xy >/dev/null 2>&1
  sleep 3
  return 0
}

# Anything covering the app is closed before a phase starts: an early run photographed a settings dialog five times
# because it sat over the page and every lookup under it missed.
dismiss_dialogs() {
  local i xy
  for i in 1 2 3; do
    xy="$(find_label "Offline translation")"
    if [ -z "$xy" ]; then return 0; fi
    say "  a dialog is up; closing it"
    xy="$(find_label "Close")"
    if [ -n "$xy" ]; then adb shell input tap $xy >/dev/null 2>&1; else adb shell input keyevent KEYCODE_BACK >/dev/null 2>&1; fi
    sleep 2
  done
}

shot() {
  adb exec-out screencap -p > "$SHOTS/$1.png" 2>/dev/null || true
  say "  wrote $SHOTS/$1.png ($(stat -c %s "$SHOTS/$1.png" 2>/dev/null || echo 0) bytes)"
}

start_app() {
  adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
  sleep 2
  adb shell am start -W -n "$ACTIVITY" >/dev/null 2>&1 || true
  sleep 12
  dismiss_dialogs
}

# --- a real video on the device
say "recording a clip on the device"
adb shell mkdir -p /sdcard/Download/VidGrab >/dev/null 2>&1 || true
adb shell screenrecord --time-limit 2 --size 320x240 /sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || say "  screenrecord failed"
adb shell chmod 644 /sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || true
say "asking MediaProvider to scan it"
for target in /storage/emulated/0/Download/VidGrab/clip.mp4 /sdcard/Download/VidGrab/clip.mp4; do
  adb shell content call --uri content://media --method scan_file --arg "$target" 2>&1 | tee -a "$OUT" || true
done
sleep 3
adb shell content query --uri content://media/external/downloads \
  --projection _display_name:relative_path 2>/dev/null | grep "Download/VidGrab" | tee -a "$OUT" || true

# --- the app's own switch that lists the phone's media, which is the only way it sees a file it did not write itself
say "turning on the phone's own media in Settings > Downloads"
start_app
tap_label "More" || true
tap_label "Settings" || true
if tap_label_above "Downloads" 560; then
  sleep 2
  list_labels
  if scroll_tap "Show all songs and videos on this phone"; then
    sleep 3
    tap_label "Allow" || true
    sleep 2
    dismiss_dialogs
    list_labels
  fi
fi

for theme in Dark Light Glass "Sky blue" "Pure black" ; do
  tag="$(echo "$theme" | tr 'A-Z ' 'a-z_')"
  say "--- theme: $theme"
  start_app
  tap_label "More" || true
  tap_label "Settings" || true
  # The theme is one row deeper than Settings: Look and language, then Theme.
  if tap_label "Look and language"; then
    sleep 2
    if tap_label "Theme"; then
      sleep 2
      tap_label "$theme" || true
      sleep 3
      dismiss_dialogs
    fi
  fi
  list_labels
  # No Back here: one press from Settings lands on the launcher, which is how an earlier run lost the app entirely.
  # The Downloads page is the same list widget as the Player, and it holds a file the app wrote itself
  # (wagha-dhikr.txt), so the panel can be opened on that row without needing the media permission at all.
  tap_label "Downloads" || true
  sleep 3
  list_labels
  xy="$(find_label "wagha-dhikr")"
  if [ -z "$xy" ]; then xy="$(find_label "clip")"; fi
  if [ -n "$xy" ]; then
    say "  holding the row at $xy"
    adb shell input swipe $xy $xy 1200 >/dev/null 2>&1 || true
    sleep 4
    list_labels
    if [ -n "$(find_label "Cancel")" ]; then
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
