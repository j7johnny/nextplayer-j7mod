#!/usr/bin/env bash
# Opens each sample in the player and records whether the app survives.
set -u
work="$1"
pkg=dev.anilbeesetti.nextplayer.j7mod
activity=dev.anilbeesetti.nextplayer.feature.player.PlayerActivity
mkdir -p "$work/logs"
adb install -r -g "$work"/*universal*.apk
adb shell appops set "$pkg" MANAGE_EXTERNAL_STORAGE allow || true
adb shell mkdir -p /sdcard/Movies/legacy
for f in "$work"/samples/*; do adb push "$f" /sdcard/Movies/legacy/ >/dev/null; done
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Movies/legacy >/dev/null || true
sleep 5
summary="$work/logs/summary.txt"
: > "$summary"
for f in "$work"/samples/*; do
  name=$(basename "$f")
  for mode in file content; do
    adb shell am force-stop "$pkg"
    adb logcat -c
    if [ "$mode" = file ]; then
      uri="file:///sdcard/Movies/legacy/$name"
    else
      id=$(adb shell content query --uri content://media/external/file \
        --projection _id --where "_display_name=\'$name\'" | sed -n 's/.*_id=\([0-9]*\).*/\1/p' | head -1)
      [ -z "$id" ] && { echo "$name $mode: not in MediaStore" >> "$summary"; continue; }
      uri="content://media/external/file/$id"
    fi
    timeout 60 adb shell am start -W -a android.intent.action.VIEW -d "$uri" -t video/x-unknown \
      --grant-read-uri-permission -n "$pkg/$activity" > /dev/null
    sleep 25
    adb exec-out screencap -p > "$work/logs/${name}-${mode}.png"
    if adb shell pidof "$pkg" > /dev/null; then state=alive; else state=GONE; fi
    adb logcat -d -b main,system,crash > "$work/logs/${name}-${mode}.log"
    crash=$(grep -c "FATAL EXCEPTION\|Fatal signal\|backtrace:" "$work/logs/${name}-${mode}.log")
    playback=$(adb shell dumpsys media_session | grep -o "PlaybackState {[^}]*" | head -1 | cut -c1-120)
    echo "$name $mode: $state, crash lines: $crash, $playback" | tee -a "$summary"
    log="$work/logs/${name}-${mode}.log"
    echo "----- crashes ($name $mode)"
    grep -n -A40 "FATAL EXCEPTION\|Fatal signal\|backtrace:" "$log" | head -120
    echo "----- player messages ($name $mode)"
    grep -iE "ExoPlayerImplInternal|PlaybackException|Playback error|ffmpeg|nextlib|MediaCodecRenderer|decoder" "$log" | tail -40
  done
done
adb shell content query --uri content://media/external/video/media --projection _display_name \
  > "$work/logs/mediastore-video.txt" || true
adb shell content query --uri content://media/external/file --projection _display_name:mime_type:media_type \
  --where "_data LIKE '%legacy%'" > "$work/logs/mediastore-files.txt" || true

# Re-encode each sample with the Cast transcoder through nextlib's instrumented test.
adb shell mkdir -p /data/local/tmp/transcode
for f in "$work"/samples/*; do adb push "$f" /data/local/tmp/transcode/ >/dev/null; done
adb logcat -c
echo "----- transcoder test starting"
(cd ../nextlib && timeout 1800 ./gradlew :media3ext:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegTranscoderTest)
status=$?
echo "----- transcoder results (exit $status)"
adb logcat -d | grep -E "FfmpegTranscoder|TestRunner|AndroidRuntime|CCodec|MediaCodec" | tail -150
exit $status
