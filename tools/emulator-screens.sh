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
# What three attempts taught, all of it in this file now:
#   - the runner has no ffmpeg: the clip is recorded on the device with screenrecord;
#   - a file in Download/VidGrab is not in the list until MediaStore has a row for it, so the scan is asked for by name
#     and the row is then queried back and logged before anything is tapped;
#   - uiautomator exposes some controls by content-desc, not text, and a substring match can land on a container that
#     spans the screen, so the smallest matching node wins and the log prints what was actually on screen.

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
  python3 - <<'PY' 2>/dev/null | head -40 | tee -a "$OUT"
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
PY
}

# The centre of the smallest node whose text or content-desc contains [want], as "x y".
find_label() {
  local want="$1" attempt xy
  for attempt in 1 2 3; do
    dump_ui
    xy="$(python3 - "$want" <<'PY'
import re, sys
want = sys.argv[1].lower()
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
    area = max(1, (x2 - x1) * (y2 - y1))
    if best is None or area < best[0]:
        best = (area, (x1 + x2) // 2, (y1 + y2) // 2)
if best:
    print(best[1], best[2])
PY
)"
    if [ -n "$xy" ]; then echo "$xy"; return 0; fi
    sleep 2
  done
  return 0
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

# Anything covering the app is closed before a phase starts: the first run photographed a settings dialog five times
# because it was sitting over the page and every lookup below it missed.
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

# --- a real file for the list
# The list is a MediaStore query, and on Android 11 a row this app did not create is only readable with the storage
# permission granted. Without it the page says "No downloads yet" even though the row is there.
say "granting the storage permission"
adb shell pm grant "$PKG" android.permission.READ_EXTERNAL_STORAGE 2>&1 | tee -a "$OUT" || true
adb shell pm grant "$PKG" android.permission.WRITE_EXTERNAL_STORAGE 2>&1 | tee -a "$OUT" || true

say "recording a clip on the device"
adb shell mkdir -p /sdcard/Download/VidGrab >/dev/null 2>&1 || true
adb shell screenrecord --time-limit 2 --size 320x240 /sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || say "  screenrecord failed"
adb shell chmod 644 /sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || true
# The app reads MediaStore's Download collection, so the file has to have a row there, not just be on disk.
say "asking MediaProvider to scan it"
for target in /storage/emulated/0/Download/VidGrab/clip.mp4 /sdcard/Download/VidGrab/clip.mp4; do
  adb shell content call --uri content://media --method scan_file --arg "$target" 2>&1 | tee -a "$OUT" || true
done
sleep 3
# Listed rather than filtered: the CLI's --where splits on spaces and errors on a quoted path.
have_row() {
  adb shell content query --uri content://media/external/downloads \
    --projection _display_name:relative_path 2>/dev/null | grep -c "Download/VidGrab" || true
}
say "downloads rows for our folder: $(have_row)"
if [ "$(have_row)" -eq 0 ]; then
  # The scan did not take. Make the row the same way any app does, so the list has something to show.
  say "no row yet; inserting one through MediaStore"
  adb shell content insert --uri content://media/external/downloads \
    --bind relative_path:s:Download/VidGrab/ --bind _display_name:s:clip.mp4 \
    --bind mime_type:s:video/mp4 --bind is_pending:i:0 2>&1 | tee -a "$OUT" || true
  sleep 2
  say "downloads rows for our folder now: $(have_row)"
fi
adb shell content query --uri content://media/external/downloads \
  --projection _display_name:relative_path:is_pending:media_type:_size 2>/dev/null | grep "Download/VidGrab" | tee -a "$OUT" || true

# The Downloads list only shows files the app itself saved, and on Android 11 a row this app did not create is not
# readable by it. The switch that makes the Player list the phone's own media is the honest way in: the app asks for the
# permission itself, and then the clip on the device is in its list.
say "turning on the phone's own media in Settings > Downloads"
adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
sleep 2
adb shell am start -W -n "$ACTIVITY" >/dev/null 2>&1 || true
sleep 12
dismiss_dialogs
tap_label "More" || true
tap_label "Settings" || true
if tap_label "Downloads"; then
  sleep 2
  if tap_label "Show all songs and videos on this phone"; then
    sleep 3
    tap_label "Allow" || true
    sleep 2
    dismiss_dialogs
  fi
fi
list_labels

for theme in Dark Light Glass "Sky blue" "Pure black" ; do
  tag="$(echo "$theme" | tr 'A-Z ' 'a-z_')"
  say "--- theme: $theme"
  adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
  sleep 2
  adb shell am start -W -n "$ACTIVITY" >/dev/null 2>&1 || true
  sleep 12
  dismiss_dialogs
  tap_label "More" || true
  sleep 2
  tap_label "Settings" || true
  sleep 2
  # The theme lives one row deeper than Settings: Look and language, then Theme. The log from the run before this one
  # is where that came from: the Settings page listed "Look and language" and no Theme row.
  if tap_label "Look and language"; then
    sleep 2
    if tap_label "Theme"; then
      sleep 2
      tap_label "$theme" || true
      sleep 3
      # A theme change recreates the activity, and the next tap can land on whatever row is under it. Whatever came up
      # gets closed before anything else is touched.
      dismiss_dialogs
    fi
  fi
  list_labels
  # No Back here: one press from Settings lands on the launcher, which is how the previous run lost the app entirely.
  tap_label "Player" || true
  sleep 2
  tap_label "Videos" || true
  sleep 3
  list_labels
  xy="$(find_label "clip")"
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
