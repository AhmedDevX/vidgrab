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

# The device's own size, once, before anything is tapped: the coordinates below are fractions of it, so the same script
# works on a 320x640 AVD and on a phone-sized one.
SIZE="$(adb shell wm size 2>/dev/null | sed 's/.*: //' | tr -d '\r')"
SW="${SIZE%x*}"; SH="${SIZE#*x}"
case "$SW" in ''|*[!0-9]*) SW=1080 ;; esac
case "$SH" in ''|*[!0-9]*) SH=1920 ;; esac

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
  local want="$1" max_y="${2:-99999}" min_y="${3:-0}" attempt xy
  for attempt in 1 2 3; do
    dump_ui
    xy="$(python3 - "$want" "$max_y" "$min_y" <<'PYFIND'
import re, sys
want, max_y = sys.argv[1].lower(), int(sys.argv[2])
min_y = int(sys.argv[3]) if len(sys.argv) > 3 else 0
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
    if cy >= max_y or cy < min_y:
        continue
    if x2 <= x1 or y2 <= y1:
        continue
    area = (x2 - x1) * (y2 - y1)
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
    adb shell input swipe "$((SW/2))" "$((SH*7/10))" "$((SW/2))" "$((SH*4/10))" 300 >/dev/null 2>&1 || true
    sleep 2
  done
  say "  could not find \"$label\" even after scrolling"
  return 1
}

# The bottom bar repeats the page names, so a tab is the same word in the strip at the bottom of the screen, never the
# page title at the top. Without this the title was tapped and the page never changed.
tab_index() {
  case "$1" in
    Download) echo 0 ;; Downloads) echo 1 ;; Player) echo 2 ;; Deeny) echo 3 ;; More) echo 4 ;; *) echo -1 ;;
  esac
}

tap_tab() {
  local xy idx x y
  xy="$(find_label "$1" 99999 "$((SH*85/100))")"
  if [ -z "$xy" ]; then
    idx="$(tab_index "$1")"
    if [ "$idx" -ge 0 ]; then
      # The bar is five equal cells; this is where the app puts them, so a dump that fails cannot stop the run.
      x=$(( SW * (2 * idx + 1) / 10 )); y=$(( SH * 86 / 100 ))
      say "  the \"$1\" tab was not in the dump; tapping its place at $x $y"
      adb shell input tap "$x" "$y" >/dev/null 2>&1
      sleep 3
      return 0
    fi
    say "  could not find the tab \"$1\""; return 1
  fi
  say "  tapping the \"$1\" tab at $xy"
  adb shell input tap $xy >/dev/null 2>&1
  sleep 3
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

# --- real media on the device
# A picture of a thumbnail needs a file whose picture cannot be mistaken for a placeholder. ffmpeg draws a colour test
# pattern with a running clock, and each clip gets a different hue, so a frame in a row is recognisable at a glance.
say "making test media on the runner"
ffmpeg -y -f lavfi -i "testsrc2=size=720x1280:rate=24:duration=6" -c:v libx264 -preset veryfast -pix_fmt yuv420p /tmp/media_one.mp4 >/dev/null 2>&1 || say "  ffmpeg could not make the first video"
ffmpeg -y -f lavfi -i "testsrc2=size=720x1280:rate=24:duration=5" -vf "hue=h=120" -c:v libx264 -preset veryfast -pix_fmt yuv420p /tmp/media_two.mp4 >/dev/null 2>&1 || true
ffmpeg -y -f lavfi -i "smptebars=size=720x1280:rate=24:duration=4" -c:v libx264 -preset veryfast -pix_fmt yuv420p /tmp/media_three.mp4 >/dev/null 2>&1 || true
ffmpeg -y -f lavfi -i "sine=frequency=440:duration=8" -c:a aac /tmp/media_song.m4a >/dev/null 2>&1 || true
adb shell mkdir -p /sdcard/Movies /sdcard/Music /sdcard/Download/VidGrab >/dev/null 2>&1 || true
for f in /tmp/media_one.mp4 /tmp/media_two.mp4 /tmp/media_three.mp4; do
  if [ -s "$f" ]; then adb push "$f" "/sdcard/Movies/$(basename "$f")" >/dev/null 2>&1 || say "  push failed for $f"; fi
done
if [ -s /tmp/media_song.m4a ]; then adb push /tmp/media_song.m4a /sdcard/Music/media_song.m4a >/dev/null 2>&1 || say "  push failed for the song"; fi
adb shell screenrecord --time-limit 2 --size 320x240 /sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || true
adb shell chmod 644 /sdcard/Download/VidGrab/clip.mp4 >/dev/null 2>&1 || true
say "asking MediaProvider to index them"
for target in /sdcard/Movies/media_one.mp4 /sdcard/Movies/media_two.mp4 /sdcard/Movies/media_three.mp4 /sdcard/Music/media_song.m4a /sdcard/Download/VidGrab/clip.mp4; do
  adb shell content call --uri content://media --method scan_file --arg "$target" 2>&1 | tee -a "$OUT" || true
done
sleep 3
adb shell content query --uri content://media/external/video/media \
  --projection _display_name:relative_path 2>/dev/null | head -10 | tee -a "$OUT" || true
adb shell content query --uri content://media/external/audio/media \
  --projection _display_name:relative_path 2>/dev/null | head -10 | tee -a "$OUT" || true

# --- the app's switch that lists the phone's own media
# Two ways in, and the log says which one worked. The switch is below the fold on Settings > Downloads and the earlier
# run could not reach it by scrolling, so the deterministic way is the app's own preference, written with the app
# stopped and the media permission granted; the UI way is still tried first and every label is logged.
say "turning on the phone's own media in Settings > Downloads"
start_app
tap_label "More" || true
tap_label "Settings" || true
if tap_label_above "Downloads" "$((SH*85/100))"; then
  sleep 2
  list_labels
  if scroll_tap "Show all songs and videos on this phone" || {
       say "  the page did not scroll; walking down it with the focus keys"
       for _ in 1 2 3 4 5 6 7 8 9 10 11 12; do adb shell input keyevent KEYCODE_DPAD_DOWN >/dev/null 2>&1 || true; done
       sleep 2
       list_labels
       scroll_tap "Show all songs and videos on this phone"
     }; then
    sleep 3
    tap_label "Allow" || true
    sleep 2
    dismiss_dialogs
    list_labels
  fi
fi

say "also setting it directly, so the screenshots do not depend on reaching that switch"
adb root 2>&1 | tee -a "$OUT" || true
adb wait-for-device >/dev/null 2>&1 || true
sleep 5
adb shell id 2>&1 | tee -a "$OUT" || true
for perm in android.permission.READ_EXTERNAL_STORAGE android.permission.READ_MEDIA_VIDEO android.permission.READ_MEDIA_AUDIO; do
  adb shell pm grant com.vidgrab.app "$perm" >/dev/null 2>&1 || true
done
adb shell am force-stop com.vidgrab.app >/dev/null 2>&1 || true
sleep 2
adb shell "mkdir -p /data/data/com.vidgrab.app/shared_prefs" >/dev/null 2>&1 || true
adb shell "cat > /data/data/com.vidgrab.app/shared_prefs/vidgrab_settings.xml <<'XEOF'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <boolean name=\"scan_media\" value=\"true\" />
</map>
XEOF" >/dev/null 2>&1 || say "  could not write the preference"
adb shell "dumpsys package com.vidgrab.app | grep -i -A3 'runtime permissions' | head -20" 2>&1 | tee -a "$OUT" || true
adb shell restorecon /data/data/com.vidgrab.app/shared_prefs/vidgrab_settings.xml >/dev/null 2>&1 || true
# The file is written as root, so it must be handed to the app's own user: a 660 file owned by root is unreadable to
# the app, which then falls back to the default and shows nothing. That is what happened in the run before this one.
APP_UID="$(adb shell stat -c %u /data/data/com.vidgrab.app 2>/dev/null | tr -d '\r')"
APP_GID="$(adb shell stat -c %g /data/data/com.vidgrab.app 2>/dev/null | tr -d '\r')"
case "$APP_UID" in ''|*[!0-9]*) APP_UID=10123 ;; esac
case "$APP_GID" in ''|*[!0-9]*) APP_GID=10123 ;; esac
adb shell chown "$APP_UID:$APP_GID" /data/data/com.vidgrab.app/shared_prefs/vidgrab_settings.xml >/dev/null 2>&1 || true
adb shell chmod 660 /data/data/com.vidgrab.app/shared_prefs/vidgrab_settings.xml >/dev/null 2>&1 || true
adb shell ls -l /data/data/com.vidgrab.app/shared_prefs/vidgrab_settings.xml 2>&1 | tee -a "$OUT" || true
adb shell "cat /data/data/com.vidgrab.app/shared_prefs/vidgrab_settings.xml" 2>&1 | tee -a "$OUT" || true

# --- the states he judges by, driven and photographed
# The emulator job runs with disable-animations, which sets the animator duration scale to 0. Every animation in the
# app then snaps to its last frame, so a picture of it proves nothing and a mid-animation frame cannot exist. Put the
# scales back for these phases: this is the only way a screenshot can say anything about how the motion looks.
say "--- driven states (animations on)"
adb shell settings put global animator_duration_scale 1 >/dev/null 2>&1 || true
adb shell settings put global window_animation_scale 1 >/dev/null 2>&1 || true
adb shell settings put global transition_animation_scale 1 >/dev/null 2>&1 || true
say "  device screen ${SW}x${SH}"

start_app
tap_tab "Downloads" || true
sleep 3
list_labels
shot "drive_1_downloads"

# The search: collapsed (as in drive_1), then one tap on the icon, then the settled expanded state. The expanded frame
# is what tells whether the bar fits the row or runs past its right edge.
xy="$(find_label "Search files")"
if [ -n "$xy" ]; then
  say "  tapping the search icon at $xy"
  adb shell input tap $xy >/dev/null 2>&1
  sleep 2
  shot "drive_2_search_open"
  # Escape closes the keyboard if it came up; it does not leave the page the way Back can.
  adb shell input keyevent 111 >/dev/null 2>&1 || true
  sleep 1
else
  say "  no search icon found on the Downloads page"
fi

# The Player tab: cover art and its own search box.
tap_tab "Player" || true
sleep 3
list_labels
shot "drive_3_player"

# The bar after a tab switch: the pill has settled on the tab that was chosen. This is the frame to measure the pill
# against the icon circle.
tap_tab "Downloads" || true
sleep 2
shot "drive_4_pill_settled"

# The home Download page, for the main button as it now stands.
tap_tab "Download" || true
sleep 2
shot "drive_5_button"

# A video row the app owns, by the app's own import. On Android 11 the Downloads page only lists files the app saved, so
# importing a test clip is the way to get a row there - and the row that had the broken picture is exactly this one.
say "  importing a test video through the app's own Import videos"
# A modal from an earlier phase swallows every tap under it; the quality picker did exactly that in the run before.
for closer in "Close" "Cancel" "x"; do
  xy="$(find_label "$closer")"
  if [ -n "$xy" ]; then say "  closing a dialog with \"$closer\" at $xy"; adb shell input tap $xy >/dev/null 2>&1; sleep 2; fi
done
tap_tab "Player" || true
sleep 3
list_labels
if tap_label "Import videos"; then
  sleep 5
  list_labels
  if tap_label "media_one"; then
    say "  picked media_one in the system picker"
    sleep 8
    list_labels
    dismiss_dialogs
  else
    say "  the picker did not list media_one"
    list_labels
  fi
else
  say "  no Import videos control on the Player page"
fi
tap_tab "Downloads" || true
sleep 4
list_labels
shot "drive_7_downloads_after_import"

# During a scroll: the device records while the list is thrown, and the frames come out of the clip. A still frame
# cannot show a lean that exists only while the list moves.
say "  recording a scroll on the Downloads page"
tap_tab "Downloads" || true
sleep 2
adb shell screenrecord --time-limit 5 --bit-rate 8000000 /sdcard/scroll.mp4 >/dev/null 2>&1 &
REC=$!
sleep 1
adb shell input swipe "$((SW/2))" "$((SH*3/4))" "$((SW/2))" "$((SH/4))" 120 >/dev/null 2>&1 || true
adb shell input swipe "$((SW/2))" "$((SH*3/4))" "$((SW/2))" "$((SH/4))" 120 >/dev/null 2>&1 || true
wait $REC 2>/dev/null || true
adb pull /sdcard/scroll.mp4 /tmp/scroll.mp4 >/dev/null 2>&1 || true
if [ -s /tmp/scroll.mp4 ] && command -v ffmpeg >/dev/null 2>&1; then
  ffmpeg -y -i /tmp/scroll.mp4 -vf fps=8 "$SHOTS/drive_6_scroll_%02d.png" >/dev/null 2>&1 || say "  ffmpeg could not read the clip"
  for f in "$SHOTS"/drive_6_scroll_*.png; do [ -f "$f" ] && say "  wrote $f ($(stat -c %s "$f" 2>/dev/null || echo 0) bytes)"; done
else
  say "  no scroll clip (ffmpeg missing or screenrecord failed)"
fi
# The scales go back to where the job left them, so nothing after this runs slower than it did before.
adb shell settings put global animator_duration_scale 0 >/dev/null 2>&1 || true
adb shell settings put global window_animation_scale 0 >/dev/null 2>&1 || true
adb shell settings put global transition_animation_scale 0 >/dev/null 2>&1 || true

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
  tap_tab "Downloads" || true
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
