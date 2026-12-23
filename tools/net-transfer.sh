#!/usr/bin/env bash
# The app on the emulator sends a real file to a real WebRTC peer on the runner, through a real coturn relay.
#
# This is the closest thing to a two-phone test that can run here: one end is the app itself on Android 11, the other is
# tools/net_peer.py on the runner, and the bytes go through coturn the same way they would between two phones on mobile
# data. What it proves: the app's transport, its pairing code, its relay settings and its chunking all work together.
# What it does not prove: a second phone, and the phone's own network conditions.
#
# It is best-effort and never changes the launch verdict: it exits 0 or 1 for its own log, and the workflow keeps the
# smoke script's exit code.

set -u
APK="${1:-emulator-apk/app-x86_64.apk}"
# A debuggable APK of the same commit, when the run built one. With it the transfer starts from an intent instead of the
# system picker: on this emulator the picker comes back to an app the low-memory killer has already taken, so the picker
# route proves nothing either way. The picker is still driven when no debug APK is there.
DEBUG_APK="${2:-}"
# The picker is the route a person actually takes, so it is tried first. The intent route (needs the debuggable build) is the
# fallback when the picker gives no code, and NET_MODE=hook skips straight to it.
MODE="${NET_MODE:-picker}"
PKG="com.vidgrab.app"
ACTIVITY="$PKG/.MainActivity"
OUT="net-transfer.log"
TURN_PORT="${TURN_PORT:-3479}"
PEER_PORT="${PEER_PORT:-3480}"
USER_NAME="wagha"
PASSWORD="testpass"
RECEIVED="/tmp/received-from-app.bin"
: > "$OUT"

say() { echo "$@" | tee -a "$OUT"; }
# Nothing here may wait forever: a streamed install that never returns held one run for fifty minutes.
# The binary is resolved on every call, because `command` is a shell builtin and cannot be handed to timeout.
# `type -P` finds the real binary on PATH and ignores any function or alias of the same name, which is the only form timeout
# can run. If there is no binary, the call runs unbounded rather than not at all.
adb() {
  local bin
  bin="$(type -P adb 2>/dev/null)"
  if [ -n "$bin" ]; then timeout 180 "$bin" "$@"; else command adb "$@"; fi
}
fail() { say "FAILED: $*"; exit 1; }

dump_ui() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
  adb pull /sdcard/ui.xml /tmp/ui.xml >/dev/null 2>&1 || true
}

# The centre of the smallest node whose text, content-desc or hint contains [want]; [index] picks the nth match.
find_label() {
  local want="$1" index="${2:-0}" attempt xy
  for attempt in 1 2 3; do
    dump_ui
    xy="$(python3 - "$want" "$index" <<'PYFIND'
import re, sys
want, index = sys.argv[1].lower(), int(sys.argv[2])
try:
    xml = open('/tmp/ui.xml', encoding='utf-8', errors='replace').read()
except Exception:
    sys.exit(0)
hits = []
for m in re.finditer(r'<node[^>]*>', xml):
    tag = m.group(0)
    labels = []
    for attr in ('text', 'content-desc', 'hint'):
        r = re.search(attr + r'="([^"]*)"', tag)
        if r and r.group(1).strip():
            labels.append(r.group(1).strip().lower())
    if not any(want in l for l in labels):
        continue
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
    if not b:
        continue
    x1, y1, x2, y2 = map(int, b.groups())
    hits.append((max(1, (x2 - x1) * (y2 - y1)), (x1 + x2) // 2, (y1 + y2) // 2))
hits.sort()
if index < len(hits):
    print(hits[index][1], hits[index][2])
PYFIND
)"
    if [ -n "$xy" ]; then echo "$xy"; return 0; fi
    sleep 2
  done
  return 0
}

# Every node text that starts with [prefix], in screen order: how the app's own code is read off the screen.
text_starting_with() {
  local prefix="$1"
  dump_ui
  python3 - "$prefix" <<'PYTEXT'
import re, sys
prefix = sys.argv[1]
try:
    xml = open('/tmp/ui.xml', encoding='utf-8', errors='replace').read()
except Exception:
    raise SystemExit
for m in re.finditer(r'<node[^>]*>', xml):
    tag = m.group(0)
    r = re.search(r'text="([^"]*)"', tag)
    if r and r.group(1).startswith(prefix):
        print(r.group(1))
        break
PYTEXT
}

# Exact match, for labels that also appear inside a longer line: the role dialog is titled "Send a file to another phone"
# and its button says "Send a file", so a substring match can tap the title instead of the button.
find_exact() {
  local want="$1" attempt xy
  for attempt in 1 2 3; do
    dump_ui
    xy="$(python3 - "$want" <<'PYEXACT'
import re, sys
want = sys.argv[1]
try:
    xml = open('/tmp/ui.xml', encoding='utf-8', errors='replace').read()
except Exception:
    sys.exit(0)
best = None
for m in re.finditer(r'<node[^>]*>', xml):
    tag = m.group(0)
    hit = False
    for attr in ('text', 'content-desc'):
        r = re.search(attr + r'="([^"]*)"', tag)
        if r and r.group(1).strip() == want:
            hit = True
    if not hit:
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
PYEXACT
)"
    if [ -n "$xy" ]; then echo "$xy"; return 0; fi
    sleep 2
  done
  return 0
}

tap_exact() {
  local xy
  xy="$(find_exact "$1")"
  if [ -z "$xy" ]; then say "  could not find an exact \"$1\""; return 1; fi
  say "  tapping \"$1\" at $xy"
  tap "$xy"
  return 0
}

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
    for attr in ('text', 'content-desc'):
        r = re.search(attr + r'="([^"]*)"', tag)
        if r and r.group(1).strip():
            seen.append(r.group(1).strip())
print('  labels: ' + ' ; '.join(dict.fromkeys(seen)))
PYLIST
}

tap() {
  local xy="$1"
  adb shell input tap $xy >/dev/null 2>&1
  sleep 2
}

tap_label() {
  local xy
  xy="$(find_label "$1")"
  if [ -z "$xy" ]; then say "  could not find \"$1\""; return 1; fi
  say "  tapping \"$1\" at $xy"
  tap "$xy"
  return 0
}

# ---- the relay, on the runner
say "starting coturn on 127.0.0.1:$TURN_PORT"
CONF=/tmp/net-turn.conf
cat > "$CONF" <<CFG
listening-port=$TURN_PORT
listening-ip=0.0.0.0
relay-ip=127.0.0.1
fingerprint
lt-cred-mech
user=$USER_NAME:$PASSWORD
realm=wagha.test
allowed-peer-ip=127.0.0.1
allowed-peer-ip=10.0.2.2
no-tls
no-dtls
no-cli
db=/tmp/net-turndb
log-file=stdout
simple-log
CFG
pkill -x turnserver 2>/dev/null || true
sleep 1
turnserver -c "$CONF" -n --allow-loopback-peers --cli-password=localonly --db=/tmp/net-turndb --log-file=stdout > /tmp/net-turn.log 2>&1 &
for _ in $(seq 1 20); do grep -qi "Relay ports initialization done" /tmp/net-turn.log && break; sleep 1; done
grep -qi "Relay ports initialization done" /tmp/net-turn.log || { tail -20 /tmp/net-turn.log | tee -a "$OUT"; fail "coturn did not start"; }

# ---- the app
if [ "$MODE" = "hook" ]; then
  say "installing the debug build for the transfer test: $DEBUG_APK"
  adb uninstall "$PKG" >/dev/null 2>&1 || true
  adb install -r "$DEBUG_APK" 2>&1 | tee -a "$OUT" | tail -2
else
  say "installing $APK"
  adb install -r "$APK" 2>&1 | tee -a "$OUT" | tail -2
fi
adb logcat -c >/dev/null 2>&1 || true
# A soft keyboard slides up over the dialogs and hides their buttons; every text field here is typed into with `input text`,
# which does not need an IME.
adb shell settings put secure show_ime_with_hard_keyboard 0 >/dev/null 2>&1 || true
for ime in $(adb shell ime list -s 2>/dev/null | tr -d '\r'); do adb shell ime disable "$ime" >/dev/null 2>&1 || true; done

# A file to send, recorded on the device so it is a real file the picker can see.
adb shell mkdir -p /sdcard/Download >/dev/null 2>&1 || true
# Straight into Download/, not a subfolder: the picker's Downloads entry lists that directory itself, so a file inside
# Download/VidGrab would show up only as a folder and the tap would never reach the file.
adb shell screenrecord --time-limit 2 --size 320x240 /sdcard/Download/send-me.mp4 >/dev/null 2>&1 || say "  screenrecord failed"
adb shell content call --uri content://media --method scan_file --arg /storage/emulated/0/Download/send-me.mp4 >/dev/null 2>&1 || true
# screenrecord finishes the mp4 (it writes the moov atom) after the recording stops, so the size right after the command is
# not the final size. The last runs compared against a file that then grew: the app sent 8646 bytes of a file we had measured
# at 6092. Wait for the size to settle before believing it.
for _ in 1 2 3 4 5 6; do
  S1=$(adb shell stat -c %s /sdcard/Download/send-me.mp4 2>/dev/null | tr -d '\r')
  sleep 2
  S2=$(adb shell stat -c %s /sdcard/Download/send-me.mp4 2>/dev/null | tr -d '\r')
  [ -n "$S2" ] && [ "$S1" = "$S2" ] && break
done
EXPECTED=$(adb shell stat -c %s /sdcard/Download/send-me.mp4 2>/dev/null | tr -d '\r')
say "the file to send is $EXPECTED bytes"

say "opening the app"
adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb shell am start -W -n "$ACTIVITY" >/dev/null 2>&1 || true
sleep 10
# A dialog sits over the app at first launch.
for _ in 1 2 3; do
  if [ -n "$(find_label 'Offline translation')" ]; then adb shell input keyevent KEYCODE_BACK >/dev/null 2>&1; sleep 2; else break; fi
done

say "setting the relay in Settings"
tap_label "More" || true
tap_label "Settings" || true
sleep 2
# The relay has its own row in Settings; older builds hid it inside the Downloads page, so fall back to that.
# The Settings menu is a scrolling list and the relay row sits below the fold.
for _ in 1 2 3 4; do
  [ -n "$(find_label 'Transfer over the internet')" ] && break
  adb shell input swipe 160 520 160 220 400 >/dev/null 2>&1 || true
  sleep 2
done
if [ -z "$(find_label 'Transfer over the internet')" ]; then
  say "  the relay row is not on screen after scrolling; what Settings shows:"
  list_labels
fi
if [ -n "$(find_label 'Transfer over the internet')" ]; then
  tap_label "Transfer over the internet" || true
else
  tap_label "Downloads" || true
fi
# The relay card sits below the Downloads card, so the page has to be scrolled to reach it.
for _ in 1 2 3 4 5 6 7 8; do
  [ -n "$(find_label 'Set the relay')" ] && break
  adb shell input swipe 160 520 160 200 400 >/dev/null 2>&1 || true
  sleep 2
done
if [ -z "$(find_label 'Set the relay')" ]; then
  say "  the relay card is not on screen; what Settings shows:"
  list_labels
fi
if tap_label "Set the relay"; then
  sleep 2
  url_xy="$(find_label 'turn:relay.example.com')"
  user_xy="$(find_label 'Username')"
  cred_xy="$(find_label 'Credential')"
  [ -n "$url_xy" ] && tap "$url_xy" && adb shell input text "turn:10.0.2.2:$TURN_PORT" >/dev/null 2>&1
  [ -n "$user_xy" ] && tap "$user_xy" && adb shell input text "$USER_NAME" >/dev/null 2>&1
  [ -n "$cred_xy" ] && tap "$cred_xy" && adb shell input text "$PASSWORD" >/dev/null 2>&1
  # No BACK here: with the soft keyboard disabled there is nothing to dismiss, and BACK closed the dialog without saving.
  sleep 1
  if ! tap_label "Save"; then
    say "  the Save button is not on screen; what the relay dialog shows:"
    list_labels
  fi
  sleep 2
  say "  relay state now: $(find_label 'turn:' >/dev/null 2>&1 && echo set || echo unknown)"
fi

# Everything that can go wrong between "the app should make a code" and "there is no code" ends here, with the evidence.
no_code_fail() {
  say "  the app showed no code; what is on screen:"
  list_labels
  say "  the window that has focus: $(adb shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus | sed 's/^ *//')"
  say "  the resumed activity: $(adb shell dumpsys activity activities 2>/dev/null | grep -m1 -E 'mResumedActivity|topResumedActivity' | sed 's/^ *//')"
  PID="$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')"
  say "  the app process: ${PID:-gone}"
  say "  anything the app logged itself:"
  adb logcat -d -t 2000 2>/dev/null | grep -E "WAGHA|vidgrab" | tail -40 | tee -a "$OUT" || true
  say "  the crash buffer:"
  adb logcat -d -b crash -t 120 2>/dev/null | tee -a "$OUT" || true
  say "  a fatal exception anywhere in the log:"
  adb logcat -d -t 2000 2>/dev/null | grep -A 30 "FATAL EXCEPTION" | tail -60 | tee -a "$OUT" || true
  fail "the app showed no code"
}

# Start the send screen from an intent with the file already in the app's own storage. Needs the debuggable build.
start_from_intent() {
  say "installing the debug build and starting the send screen from an intent"
  adb uninstall "$PKG" >/dev/null 2>&1 || true
  adb install -r "$DEBUG_APK" 2>&1 | tee -a "$OUT" | tail -2
  # The file is already in Download/, where the app can read it with the storage permission it declares.
  adb shell pm grant "$PKG" android.permission.READ_EXTERNAL_STORAGE >/dev/null 2>&1 || true
  say "  the file the app will read is $(adb shell stat -c %s /sdcard/Download/send-me.mp4 2>/dev/null | tr -d '\r') bytes"
  adb shell am start -n "$ACTIVITY" -a com.vidgrab.app.NET_TEST_SEND \
    --es file /sdcard/Download/send-me.mp4 2>&1 | tail -2 | tee -a "$OUT" || true
  sleep 4
  # A fresh install shows the offline-translation dialog over everything; the send screen is behind it.
  for _ in 1 2 3; do
    if [ -n "$(find_label 'Offline translation')" ]; then adb shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true; sleep 2; else break; fi
  done
  sleep 6
}

if [ "$MODE" = "hook" ]; then
  start_from_intent
  say "reading the app's code"
  OFFER="$(text_starting_with 'WAGHA1:')"
  [ -n "$OFFER" ] || no_code_fail
  say "  the app's code is ${#OFFER} characters"
else
  say "opening Share"
  tap_label "Download" || true
  sleep 1
  tap_label "More" || true
  tap_label "Share" || true
  sleep 2
  tap_label "Send a file to another phone" || fail "the internet row is not on the Share page"
  sleep 2
  tap_exact "Send a file" || fail "the send role did not open"
  # The role button opens the system file picker; the app only makes its code once a file has been chosen. DocumentsUI
  # lands on Recent first, and a scripted tap inside it does not always activate the row, so try three ways in.
  code_ready() { [ -n "$(text_starting_with 'WAGHA1:')" ]; }
  OFFER=""
  for attempt in 1 2 3; do
    code_ready && break
    if [ -z "$(find_label 'send-me.mp4')" ]; then
      tap_exact "Downloads" || tap_label "Downloads" || true
      sleep 3
    fi
    if [ -n "$(find_label 'send-me.mp4')" ]; then
      say "  picker attempt $attempt: the file is listed"
      case $attempt in
        1) tap_label 'Preview the file send-me.mp4' || tap_label 'send-me.mp4' || true ;;
        2) tap_label 'send-me.mp4' || true; sleep 1; adb shell input keyevent KEYCODE_DPAD_CENTER >/dev/null 2>&1 || true ;;
        3) adb shell input keyevent KEYCODE_TAB >/dev/null 2>&1 || true
           adb shell input keyevent KEYCODE_TAB >/dev/null 2>&1 || true
           adb shell input keyevent KEYCODE_ENTER >/dev/null 2>&1 || true ;;
      esac
      sleep 4
    else
      say "  picker attempt $attempt: the file is not listed"
    fi
    say "  focus now: $(adb shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus | sed 's/^ *//')"
  done
  say "reading the app's code"
  OFFER="$(text_starting_with 'WAGHA1:')"
  if [ -z "$OFFER" ] && [ -f "$DEBUG_APK" ]; then
    say "  the picker route gave no code; what it saw:"
    list_labels
    say "  the app process: $(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r' || echo gone)"
    say "  the crash buffer:"
    adb logcat -d -b crash -t 200 2>/dev/null | grep -m1 -A 18 "Abort message" | tee -a "$OUT" || true
    adb logcat -d -b crash -t 200 2>/dev/null | grep -m1 "Fatal signal" | tee -a "$OUT" || true
    start_from_intent
    OFFER="$(text_starting_with 'WAGHA1:')"
  fi
  [ -n "$OFFER" ] || no_code_fail
  say "  the app's code is ${#OFFER} characters"
fi

say "answering it from the runner"
timeout 120 python3 tools/net_peer.py --offer "$OFFER" --out "$RECEIVED" \
  --turn-host 127.0.0.1 --turn-port "$TURN_PORT" --turn-user "$USER_NAME" --turn-credential "$PASSWORD" \
  > /tmp/net-peer.log 2>&1 &
PEER_PID=$!
for _ in $(seq 1 30); do grep -q "^ANSWER " /tmp/net-peer.log && break; sleep 1; done
ANSWER="$(grep '^ANSWER ' /tmp/net-peer.log | head -1 | cut -c8-)"
[ -n "$ANSWER" ] || { tail -20 /tmp/net-peer.log | tee -a "$OUT"; fail "the peer produced no answer"; }
say "  the answer is ${#ANSWER} characters"

say "pasting the answer into the app"
answer_xy="$(find_label 'Paste the other phone code here')"
[ -n "$answer_xy" ] || fail "the answer field is not on screen"
tap "$answer_xy"
adb shell input text "$ANSWER" >/dev/null 2>&1
sleep 2
tap_label "Connect" || fail "no Connect button"
say "  connected; waiting for the file"

wait $PEER_PID || true
tail -6 /tmp/net-peer.log | tee -a "$OUT"

# Read the file's size again now that everything has settled; the value taken before the transfer can be stale.
EXPECTED=$(adb shell stat -c %s /sdcard/Download/send-me.mp4 2>/dev/null | tr -d '\r')
GOT=$(stat -c %s "$RECEIVED" 2>/dev/null || echo 0)
say "received $GOT bytes, sent $EXPECTED bytes"
# A size match is not enough: compare the bytes themselves.
WANT_SUM=$(adb shell sha256sum /sdcard/Download/send-me.mp4 2>/dev/null | tr -d '\r' | cut -d' ' -f1)
GOT_SUM=$(sha256sum "$RECEIVED" 2>/dev/null | cut -d' ' -f1)
say "  sent sha256 $WANT_SUM"
say "  got  sha256 $GOT_SUM"
if [ "$GOT" = "0" ]; then fail "nothing arrived"; fi
if [ "$EXPECTED" != "$GOT" ]; then fail "size mismatch: $GOT of $EXPECTED"; fi
if [ -n "$WANT_SUM" ] && [ "$WANT_SUM" != "$GOT_SUM" ]; then fail "the bytes differ even though the sizes match"; fi

say "OK: the app sent $GOT bytes through coturn to the peer on the runner"
exit 0
