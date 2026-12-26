#!/usr/bin/env bash
# Where the merge's time goes, measured on the emulator with the platform's own MediaMuxer.
#
# Builds a pair shaped like his download (720p H.264 with B-frames, AAC 44.1k, both fragmented MP4), compiles
# tools/mux-bench/Bench.java against the platform jar, dexes it with d8 and runs it on the running emulator with
# app_process. Never fails the job: a bench that cannot run prints why and exits 0.
set -uo pipefail

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
AJ="$(ls -d "$SDK"/platforms/android-*/android.jar 2>/dev/null | head -1)"
D8="$(ls "$SDK"/build-tools/*/d8 2>/dev/null | head -1)"
if [ -z "$AJ" ] || [ -z "$D8" ]; then
  echo "mux-bench: no android.jar or d8 under $SDK"; exit 0
fi

if ! command -v ffmpeg >/dev/null 2>&1; then
  echo "mux-bench: installing ffmpeg"
  sudo apt-get update -qq >/dev/null 2>&1
  sudo apt-get install -y -qq ffmpeg >/dev/null 2>&1 || { echo "mux-bench: no ffmpeg, cannot build the pair"; exit 0; }
fi

WORK="$(mktemp -d)"
echo "mux-bench: pair in $WORK"
ffmpeg -y -v error -f lavfi -i "testsrc2=size=1280x720:rate=30000/1001" -t 120 \
  -c:v libx264 -preset ultrafast -b:v 940k -g 60 -bf 3 -pix_fmt yuv420p \
  -movflags +frag_keyframe+empty_moov+default_base_moof -f mp4 "$WORK/v.mp4" || exit 0
ffmpeg -y -v error -f lavfi -i "sine=frequency=440:sample_rate=44100:duration=120" -ac 2 \
  -c:a aac -b:a 128k -movflags +frag_keyframe+empty_moov+default_base_moof -frag_duration 5000000 \
  -f mp4 "$WORK/a.m4a" || exit 0
ls -l "$WORK"

mkdir -p "$WORK/classes" "$WORK/dex"
javac -nowarn -source 8 -target 8 -bootclasspath "$AJ" -d "$WORK/classes" tools/mux-bench/Bench.java || exit 0
"$D8" --lib "$AJ" --output "$WORK/dex" $(find "$WORK/classes" -name '*.class') || exit 0

adb push "$WORK/v.mp4" /data/local/tmp/v.mp4 >/dev/null || exit 0
adb push "$WORK/a.m4a" /data/local/tmp/a.m4a >/dev/null || exit 0
adb push "$WORK/dex/classes.dex" /data/local/tmp/bench.dex >/dev/null || exit 0

adb shell "CLASSPATH=/data/local/tmp/bench.dex app_process /system/bin Bench /data/local/tmp/v.mp4 /data/local/tmp/a.m4a /data/local/tmp/out" 2>&1 | grep -v '^W/' | tee mux-bench.log
echo "mux-bench: done"
exit 0
