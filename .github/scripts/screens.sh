#!/usr/bin/env bash
# Installs Claude Dev on the emulator, opens every screen, saves screenshots,
# and reports crashes. Screenshots are printed as base64 between markers so
# they can be read back from the job log.
set -u
PKG=com.claudedev.app
APK=app/build/outputs/apk/debug/app-debug.apk
mkdir -p shots
# The emulator's own launcher sometimes shows "isn't responding"; tap Wait so it doesn't cover the app.
dismiss_anr() {
  adb shell uiautomator dump /sdcard/anr.xml >/dev/null 2>&1
  if adb shell cat /sdcard/anr.xml | grep -q "isn't responding"; then
    local b; b=$(adb shell cat /sdcard/anr.xml | grep -o 'text="Wait"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
    if [ -n "$b" ]; then local n; n=($(echo "$b" | tr -d '[]' | tr ',' ' ')); adb shell input tap $(( (n[0] + n[2]) / 2 )) $(( (n[1] + n[3]) / 2 )); echo "dismissed a system 'not responding' dialog"; sleep 1; fi
  fi
}
shot() {
  sleep "${2:-4}"; dismiss_anr; adb exec-out screencap -p > "shots/$1.png"
  echo "shot $1: $(stat -c %s shots/$1.png) bytes, app pid=$(adb shell pidof $PKG), top=$(adb shell dumpsys activity activities | grep -m1 -o 'topResumedActivity=[^ ]* [^ ]* [^ ]*')"
}
# Pass the whole am command as one string so the device shell keeps quoted extras intact.
start() { adb shell "am start -n $PKG/.MainActivity $*" >/dev/null; }
tap_text() {  # tap the first on-screen element whose text matches
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  local b; b=$(adb shell cat /sdcard/ui.xml | grep -o "text=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
  [ -z "$b" ] && { echo "tap_text: '$1' not found"; return 1; }
  local n; n=($(echo "$b" | tr -d '[]' | tr ',' ' '))
  adb shell input tap $(( (n[0] + n[2]) / 2 )) $(( (n[1] + n[3]) / 2 )); echo "tapped '$1'"
}

adb install -r "$APK" || exit 1
adb logcat -c

# 1. First launch: the connect screen.
start; shot 1-connect 6

# 2. Skip the connect screen with a placeholder code (never sent anywhere: no message is sent to Claude).
adb shell am force-stop $PKG
cat > prefs.xml <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="connect_code">sk-ant-placeholder-for-screenshots-0000</string><boolean name="ask_before_actions" value="true" /></map>
XML
adb push prefs.xml /data/local/tmp/prefs.xml >/dev/null
adb shell "run-as $PKG mkdir -p shared_prefs && cat /data/local/tmp/prefs.xml | run-as $PKG sh -c 'cat > shared_prefs/claude_dev.xml'"

# 3. Chat with local slash commands (they run on the phone, no API call).
start "--ei tab 0 --es run '/projects;;/new demo-app web;;/files demo-app;;/os js var a=[3,1,2]; a.sort().join(\"-\");;/run welcome;;/vm create demo web-server;;/os pkg install sheets;;/os open /apps/sheets;;/status'"
shot 2-chat 12
echo "===== CLAUDE PROJECTS FOLDER ====="
adb shell ls -la "'/sdcard/Documents/Claude Projects'" "'/sdcard/Documents/Claude Projects/welcome'" || true

# 4. One real message: with the placeholder code the API must answer 401, and the app must
#    show "Connect code rejected". This proves the Claude SDK builds and sends requests on Android.
start "--ei tab 0 --es run 'Hello Claude'"
shot 2b-chat-api 12
dismiss_anr
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
if adb shell cat /sdcard/ui.xml | grep -q "Connect code rejected"; then echo "API CHECK: PASS (got 401 handled)"; else echo "API CHECK: FAIL"; adb shell cat /sdcard/ui.xml | grep -o 'text="[^"]*"' | tail -15; fi

start "--ei tab 0 --es run '/config welcome version=1.1 env=GREETING=hello args=--demo;;/run welcome'"
shot 2c-app-config 8
start "--ei tab 1"; shot 3a-projects 5
start "--ei tab 2 --es file welcome"; shot 3b-files 4
start "--ei tab 2 --es file welcome/app.js"; shot 3c-code-view 4
start "--ei tab 2 --es file welcome/index.html"; shot 3d-code-view-html 4
# Edit mode: tap the pencil, put the cursor at the end of line 3 (<head>), type, and press Enter (auto-indent).
start "--ei tab 2 --es file welcome/app.js"; sleep 3
tap_desc() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  local b; b=$(adb shell cat /sdcard/ui.xml | grep -o "content-desc=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 | grep -o '\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]')
  [ -z "$b" ] && { echo "tap_desc: '$1' not found"; return 1; }
  local n; n=($(echo "$b" | tr -d '[]' | tr ',' ' '))
  adb shell input tap $(( (n[0] + n[2]) / 2 )) $(( (n[1] + n[3]) / 2 )); echo "tapped '$1'"
}
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
echo "edit buttons: $(adb shell cat /sdcard/ui.xml | grep -o 'content-desc="Edit"[^>]*bounds="[^"]*"' | grep -o 'bounds="[^"]*"' | tr '\n' ' ')"
adb shell input tap 765 190; sleep 2   # the pencil (Edit) button in the editor's top bar
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
echo "editor status: $(adb shell cat /sdcard/ui.xml | grep -o 'text="Ln [^"]*"')"
adb shell input tap 700 545; sleep 1          # end of line 6 "});"
adb shell input keyevent KEYCODE_MOVE_END
adb shell input keyevent KEYCODE_ENTER
adb shell input text "function%sgreet(name)%s{"
adb shell input keyevent KEYCODE_ENTER
adb shell input text "return%s'Hi%s'%s+%sname;"
sleep 1; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
echo "after typing: $(adb shell cat /sdcard/ui.xml | grep -o 'text="Ln [^"]*"')"
shot 3e-code-editing 1
start "--ei tab 4"; shot 3-vms
start "--ei tab 5"; shot 4-minios 6
# OS Creator: make an OS, boot it, and show its desktop in the Mini OS window.
start "--ei tab 0 --es run '/osc create NovaOS desktop;;/os osctl info NovaOS;;/osc boot NovaOS;;/os hello world;;/os rocket'"
shot 4b-os-chat 10
start "--ei tab 5"; shot 4c-os-desktop 6
start "--ei tab 3"; shot 6-browser 12
start "--ei tab 6"; shot 7-devtools
start "--ei tab 0 --es run '/humanize on;;/status'"; shot 2d-humanize 6
start "--ei tab 7"; shot 8-settings 6
# Android Emulator: open the welcome app on a Pixel 8, tap its button, then a tablet in landscape.
start "--ei tab 0 --es run '/emu start pixel8;;/emu open welcome;;/emu tap Tap me;;/emu js Android.toast(\"Hello from Android\");;/emu logs'"
shot 9a-emu-chat 10
start "--ei tab 8"; shot 9b-emulator-phone 5
start "--ei tab 0 --es run '/emu start tablet;;/emu rotate;;/emu home'"
sleep 6
start "--ei tab 8"; shot 9c-emulator-tablet 5

echo "===== CRASHES ====="
adb logcat -b crash -d | head -150 || true
adb logcat -d | grep -E -A 30 "FATAL EXCEPTION" | head -150 || true
echo "===== PROCESS EVENTS ====="
adb logcat -d -b main -b system | grep -i -E "claudedev" | grep -i -E "kill|died|anr|crash|start proc|low memory|exception" | head -40 || true
echo "===== APP ERRORS ====="
adb logcat -d '*:E' | grep -i -E "claudedev|AndroidRuntime|chromium.*Uncaught" | head -60 || true
echo "===== END LOGS ====="

for f in shots/*.png; do
  n=$(basename "$f" .png)
  if command -v convert >/dev/null; then convert "$f" -resize 50% -quality 75 "shots/$n.jpg"; out="shots/$n.jpg";
  elif command -v ffmpeg >/dev/null; then ffmpeg -loglevel error -y -i "$f" -vf scale=iw/2:-1 -q:v 4 "shots/$n.jpg"; out="shots/$n.jpg";
  else out="$f"; fi
  echo "=====SHOT $n $(basename "$out")====="; base64 -w 0 "$out"; echo; echo "=====END SHOT====="
done
