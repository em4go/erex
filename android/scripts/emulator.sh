#!/usr/bin/env bash
# Runs Hex's Android keyboard on a headless emulator for behavior and UI checks, so the phone is only
# needed for speed, memory, haptics, thermals and real speech. The first run creates a Pixel 8, API 35,
# Spanish, 2 vCPU / 2 GiB AVD (HEX_AVD_CORES/HEX_AVD_RAM) and boots it without a window; screenshots and
# `adb shell` work as usual.
#
#   android/scripts/emulator.sh start [--wipe] [--locale es-ES]
#   android/scripts/emulator.sh install [apk]
#   android/scripts/emulator.sh status
#   android/scripts/emulator.sh reset
#   android/scripts/emulator.sh screenshot [png]
#   android/scripts/emulator.sh stop
#
# Environment: ANDROID_HOME, HEX_AVD (hex-func), HEX_AVD_PORT (5556), HEX_AVD_API (35),
# HEX_LOCALE (es-ES), HEX_AVD_RAM (2048), HEX_AVD_CORES (2), HEX_MIN_AVAILABLE_MB (6000).
set -euo pipefail

# start/install se ejecutan dentro de un cgroup con límite de memoria: si el
# workflow se pasa, el OOM killer mata el emulador/build, no el host.
# HEX_MEMORY_SCOPE=1 evita la recursión al reejecutar.
case "${1:-}" in
  start|install)
    if [ "${HEX_MEMORY_SCOPE:-0}" != 1 ]; then
      if command -v systemd-run >/dev/null 2>&1 && [ -n "${XDG_RUNTIME_DIR:-}" ] \
        && systemd-run --user --scope -- true >/dev/null 2>&1; then
        export HEX_MEMORY_SCOPE=1
        exec systemd-run --user --scope --collect \
          -p MemoryHigh=8G -p MemoryMax=9G -p MemorySwapMax=1G \
          -- "$0" "$@"
      fi
      echo "emulator: aviso: no se pudo aplicar el cgroup de memoria; se usan solo los límites del script" >&2
    fi
    ;;
esac

sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
[ -x "$sdk/platform-tools/adb" ] || { echo "emulator: missing adb in $sdk/platform-tools" >&2; exit 1; }
avd=${HEX_AVD:-hex-func}
port=${HEX_AVD_PORT:-5556}
api=${HEX_AVD_API:-35}
locale=${HEX_LOCALE:-es-ES}
avd_ram=${HEX_AVD_RAM:-2048}
avd_cores=${HEX_AVD_CORES:-2}
min_available_mb=${HEX_MIN_AVAILABLE_MB:-6000}
serial=emulator-$port
image="system-images;android-$api;google_apis;arm64-v8a"
script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
android_dir=$(dirname "$script_dir")
log=$android_dir/build/emulator-$avd.log
apk=$android_dir/app/build/outputs/apk/debug/app-debug.apk
adb=("$sdk/platform-tools/adb" -s "$serial")

die() { echo "emulator: $*" >&2; exit 1; }
running() { "${adb[@]}" get-state >/dev/null 2>&1; }
booted() { [ "$("${adb[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }

# Evita arrancar el emulador cuando Gradle/Kotlin u otros procesos ya han dejado
# el sistema sin margen. Sin esto, un arranque puede acabar en thrashing global.
check_memory() {
  local avail_kb
  avail_kb=$(awk '/^MemAvailable:/{print $2}' /proc/meminfo)
  if [ -n "$avail_kb" ] && [ "$avail_kb" -lt $((min_available_mb * 1024)) ]; then
    die "solo $((avail_kb / 1024)) MiB disponibles; se necesitan ${min_available_mb} MiB. Libera memoria (./gradlew --stop) o ajusta HEX_MIN_AVAILABLE_MB."
  fi
}

# adb wait-for-device has no timeout: an emulator that dies at launch (no KVM, GPU crash) leaves this
# script waiting forever. Bound it and point at the log instead.
wait_device() {
  local i
  for i in $(seq 1 60); do
    [ "$("${adb[@]}" get-state 2>/dev/null)" = device ] && return 0
    sleep 1
  done
  tail -20 "$log" >&2 2>/dev/null || true
  die "the emulator did not appear on $serial within a minute (log: $log)"
}

# macOS sed and GNU sed differ on -i; this script runs on both.
sedi() { if sed --version >/dev/null 2>&1; then sed -i "$@"; else sed -i '' "$@"; fi; }

wait_boot() {
  local i
  for i in $(seq 1 120); do
    if booted; then return 0; fi
    sleep 1
  done
  tail -20 "$log" >&2 2>/dev/null || true
  die "the emulator did not finish booting in two minutes (log: $log)"
}

reboot_and_wait() {
  local i
  "${adb[@]}" reboot >/dev/null 2>&1 || true
  for i in $(seq 1 30); do
    running || break
    sleep 1
  done
  wait_device
  wait_boot
}

ensure_avd() {
  [ -x "$sdk/emulator/emulator" ] || die "missing the Android emulator in $sdk"
  local avdmanager=$sdk/cmdline-tools/latest/bin/avdmanager
  local sdkmanager=$sdk/cmdline-tools/latest/bin/sdkmanager
  [ -x "$avdmanager" ] || die "missing avdmanager in $sdk/cmdline-tools/latest/bin"
  if "$avdmanager" list avd 2>/dev/null | grep -q "Name: $avd$"; then return; fi
  "$sdkmanager" --list_installed 2>/dev/null | grep -q "system-images/android-$api/google_apis/arm64-v8a" \
    || die "missing $image; run: $sdkmanager '$image'"
  echo "creating AVD $avd ($image)"
  echo no | "$avdmanager" create avd -n "$avd" -k "$image" -d pixel_8 --force >/dev/null
  local cfg=$HOME/.android/avd/$avd.avd/config.ini
  sedi "s/^hw.ramSize=.*/hw.ramSize=$avd_ram/" "$cfg"
  sedi "s/^hw.cpu.ncore=.*/hw.cpu.ncore=$avd_cores/" "$cfg"
  sedi 's/^hw.gpu.enabled=.*/hw.gpu.enabled=yes/' "$cfg"
  sedi 's/^hw.gpu.mode=.*/hw.gpu.mode=swiftshader_indirect/' "$cfg"
  sedi 's/^disk.dataPartition.size=.*/disk.dataPartition.size=8G/' "$cfg"
}

enable_hex() {
  if "${adb[@]}" shell pm list packages 2>/dev/null | grep -q '^package:ly.anoma.hex$'; then
    "${adb[@]}" shell ime enable ly.anoma.hex/.keyboard.HexKeyboard >/dev/null 2>&1 || true
    "${adb[@]}" shell ime set ly.anoma.hex/.keyboard.HexKeyboard >/dev/null 2>&1 || true
    "${adb[@]}" shell pm grant ly.anoma.hex android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
    "${adb[@]}" shell pm grant ly.anoma.hex android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
  fi
}

configure() {
  local current
  "${adb[@]}" shell settings put global window_animation_scale 0
  "${adb[@]}" shell settings put global transition_animation_scale 0
  "${adb[@]}" shell settings put global animator_duration_scale 0
  "${adb[@]}" shell settings put system screen_off_timeout 2147483647
  "${adb[@]}" shell settings put secure show_ime_with_hard_keyboard 1
  "${adb[@]}" shell svc power stayon true
  "${adb[@]}" shell wm dismiss-keyguard >/dev/null 2>&1 || true

  current=$("${adb[@]}" shell getprop persist.sys.locale 2>/dev/null | tr -d '\r')
  if [ -n "$locale" ] && [ "$current" != "$locale" ]; then
    if out=$("${adb[@]}" root 2>&1) && ! printf '%s' "$out" | grep -q 'cannot run as root'; then
      "${adb[@]}" wait-for-device
      "${adb[@]}" shell setprop persist.sys.locale "$locale"
      reboot_and_wait
    else
      echo "emulator: cannot set the locale without adb root; staying at ${current:-the image locale}" >&2
    fi
  fi
  enable_hex
}

build_apk() {
  local java=${JAVA_HOME:-}
  if [ -z "$java" ] && [ -d /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ]; then
    java=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
  fi
  if [ -n "$java" ]; then export JAVA_HOME="$java"; fi
  (cd "$android_dir" && ./gradlew :app:assembleDebug)
}

cmd_start() {
  local wipe=no
  while [ $# -gt 0 ]; do
    case "$1" in
      --wipe) wipe=yes; shift ;;
      --locale) locale=$2; shift 2 ;;
      *) die "unknown option: $1" ;;
    esac
  done
  if running; then
    wait_boot
    configure
    echo "Hex emulator already running on $serial"
    return
  fi
  check_memory
  ensure_avd
  mkdir -p "$(dirname "$log")"
  echo "booting $avd on $serial (log: $log)"
  local extra=()
  if [ "$wipe" = yes ]; then extra+=(-wipe-data); fi
  nohup "$sdk/emulator/emulator" -avd "$avd" -port "$port" -no-window -no-audio -no-boot-anim \
    -memory "$avd_ram" -cores "$avd_cores" -gpu swiftshader_indirect -no-snapshot \
    ${extra[@]+"${extra[@]}"} >"$log" 2>&1 &
  wait_device
  wait_boot
  configure
  echo "Hex emulator ready on $serial"
}

cmd_install() {
  local file=${1:-}
  if [ -z "$file" ]; then
    echo "building the debug APK"
    build_apk
    file=$apk
  fi
  [ -f "$file" ] || die "no APK at $file"
  running && booted || cmd_start
  "${adb[@]}" install -r "$file" | tail -1
  configure
  echo "installed $(shasum -a 256 "$file" | cut -d' ' -f1)  $file"
  "${adb[@]}" shell dumpsys package ly.anoma.hex 2>/dev/null | sed -n 's/^ *versionName=//p' | head -1
}

cmd_status() {
  if ! running; then
    echo "emulator: $avd ($serial) stopped"
    return
  fi
  local state=booting
  if booted; then state=booted; fi
  echo "emulator: $avd ($serial) $state"
  echo "locale: $("${adb[@]}" shell getprop persist.sys.locale 2>/dev/null | tr -d '\r')"
  echo "keyboard: $("${adb[@]}" shell settings get secure default_input_method 2>/dev/null | tr -d '\r')"
  echo "hex: $("${adb[@]}" shell dumpsys package ly.anoma.hex 2>/dev/null | sed -n 's/^ *versionName=//p' | head -1 || true)"
}

cmd_reset() {
  running && booted || die "start the emulator first"
  "${adb[@]}" shell pm clear ly.anoma.hex >/dev/null 2>&1 || die "Hex is not installed"
  "${adb[@]}" shell am force-stop ly.anoma.hex >/dev/null 2>&1 || true
  "${adb[@]}" logcat -c >/dev/null 2>&1 || true
  configure
  echo "Hex's data is cleared and it is the keyboard again"
}

cmd_screenshot() {
  local file=${1:-$android_dir/build/emulator-$avd.png}
  running || die "start the emulator first"
  mkdir -p "$(dirname "$file")"
  "${adb[@]}" exec-out screencap -p >"$file"
  echo "$file"
}

cmd_stop() {
  if ! running; then
    echo "emulator: $avd ($serial) already stopped"
    return
  fi
  "${adb[@]}" emu kill >/dev/null 2>&1 || pkill -f "emulator.*-avd $avd" || true
  local i
  for i in $(seq 1 30); do
    running || break
    sleep 1
  done
  echo "emulator: $avd ($serial) stopped"
}

usage() {
  sed -n '2,/^set -euo pipefail$/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//'
}

case "${1:-}" in
  start) shift; cmd_start "$@" ;;
  install) shift; cmd_install "$@" ;;
  status) shift; cmd_status ;;
  reset) shift; cmd_reset ;;
  screenshot) shift; cmd_screenshot "$@" ;;
  stop) shift; cmd_stop ;;
  *) usage; exit 2 ;;
esac