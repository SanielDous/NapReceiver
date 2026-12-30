#!/usr/bin/env bash
# The emulator of the big run (e2e/big-run/README.md), on a Linux runner of GitHub Actions.
#
#   emulator.sh install <api>   installs the emulator and the system image of images.txt, pinned
#   emulator.sh start <api>     creates the AVD and starts the emulator, waits until it has booted
#   emulator.sh wait-boot       waits until Android has booted (also after `adb reboot`)
#   emulator.sh wifi-path       checks that the emulator's Wi-Fi reaches the host (prints ok, failed or unknown)
#   emulator.sh describe        prints what runs: emulator version and build fingerprint
#   emulator.sh stop            ends the emulator
#
# The pull request runs use reactivecircus/android-emulator-runner, which installs whatever Google
# published last. The big run must be repeatable, so it installs the files of images.txt, checked
# by their SHA-1. sdkmanager installs the package first (it writes the package.xml avdmanager
# needs); if what it installed is not the pinned revision, the pinned files replace it. The AVD is
# the one the action creates (no device profile, two cores) with the action's emulator options, so
# that both see the same phone, but with the navigation bar of a phone (see start).
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
sdk=${ANDROID_HOME:?ANDROID_HOME is not set}
tools="$sdk/cmdline-tools/latest/bin"
repository=https://dl.google.com/android/repository
port=5554
avd=bigrun
# As the action: the AVDs in ~/.android/avd, and adb of the SDK first on the path.
export ANDROID_AVD_HOME="$HOME/.android/avd"
export PATH="$sdk/platform-tools:$PATH"

pinned() { # pinned <kind> <api> -> "revision file sha1"
  awk -v kind="$1" -v api="$2" '$1 == kind && $2 == api { print $3, $4, $5 }' "$here/images.txt"
}

fetch() { # fetch <url> <sha1> <file>
  curl -fsSL --retry 3 --retry-all-errors -o "$3" "$1"
  echo "$2  $3" | sha1sum -c --quiet || { echo "::error::$1 does not have the pinned SHA-1 $2" >&2; exit 1; }
}

# sdkmanager gives up at the first dropped connection ("Connection reset", run 52810851316), and
# one of some hundred jobs then says nothing. Only this download is tried again, never a test.
download() { # download <package>...
  local attempt
  for attempt in 1 2 3; do
    if "$tools/sdkmanager" --install "$@" > /dev/null; then return 0; fi
    ((attempt < 3)) || break
    echo "::warning::sdkmanager could not install $*; trying again in $((attempt * 20)) s."
    sleep $((attempt * 20))
  done
  echo "::error::sdkmanager could not install $* in 3 attempts" >&2
  exit 1
}

installed_revision() { # the revision in a package.xml, as major[.minor[.micro]]
  python3 -I - "$1" <<'EOF'
import re, sys
text = open(sys.argv[1], encoding="utf-8").read()
revision = re.search(r"<revision>(.*?)</revision>", text, re.S).group(1)
print(".".join(re.findall(r"<(?:major|minor|micro)>(\d+)<", revision)))
EOF
}

install() {
  local api=$1 work
  work=$(mktemp -d)
  yes | "$tools/sdkmanager" --licenses > /dev/null || true

  read -r revision file sha1 <<< "$(pinned emulator -)"
  download emulator platform-tools
  if [[ "$(installed_revision "$sdk/emulator/package.xml")" != "$revision" ]]; then
    echo "Installing the pinned emulator $revision ($file)."
    fetch "$repository/$file" "$sha1" "$work/emulator.zip"
    cp "$sdk/emulator/package.xml" "$work/emulator-package.xml"
    rm -rf "$sdk/emulator"
    unzip -q "$work/emulator.zip" -d "$sdk"
    python3 -I - "$work/emulator-package.xml" "$revision" > "$sdk/emulator/package.xml" <<'EOF'
import re, sys
text = open(sys.argv[1], encoding="utf-8").read()
major, minor, micro = (sys.argv[2].split(".") + ["0", "0"])[:3]
new = f"<revision><major>{major}</major><minor>{minor}</minor><micro>{micro}</micro></revision>"
print(re.sub(r"<revision>.*?</revision>", new, text, count=1, flags=re.S), end="")
EOF
  fi

  read -r revision file sha1 <<< "$(pinned image "$api")"
  [[ -n "$revision" ]] || { echo "::error::images.txt pins no image for API $api" >&2; exit 1; }
  local package="system-images;android-$api;google_apis;x86_64"
  local dir="$sdk/system-images/android-$api/google_apis/x86_64"
  download "$package"
  if [[ "$(installed_revision "$dir/package.xml")" != "$revision" ]]; then
    echo "Installing the pinned image of API $api, revision $revision ($file)."
    fetch "$repository/sys-img/google_apis/$file" "$sha1" "$work/image.zip"
    cp "$dir/package.xml" "$work/image-package.xml"
    rm -rf "$dir"
    mkdir -p "$(dirname "$dir")"
    unzip -q "$work/image.zip" -d "$(dirname "$dir")"
    sed -E "0,/<major>[0-9]+<\/major>/s//<major>$revision<\/major>/" "$work/image-package.xml" > "$dir/package.xml"
  fi
  rm -rf "$work"
  echo "Pinned: emulator $(installed_revision "$sdk/emulator/package.xml"), image of API $api revision $(installed_revision "$dir/package.xml")."
}

wait_boot() {
  local deadline=$((SECONDS + 600))
  adb -s "emulator-$port" wait-for-device
  until [[ "$(adb -s "emulator-$port" shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" == 1 ]]; do
    ((SECONDS < deadline)) || { echo "::error::The emulator did not boot within 10 minutes." >&2; exit 1; }
    sleep 2
  done
  # A new emulator has no alarm sound set until the media scanner has found its sounds, a minute
  # or so after the boot: a test of the alarm tone that comes first then hears nothing and fails
  # in its first run only (trial 13c, run 51339673990: "sound set=false" on API 33, 36, 37.2).
  # A phone in use has one; wait for it as for the boot.
  until [[ "$(adb -s "emulator-$port" shell settings get system alarm_alert 2> /dev/null | tr -d '\r')" == content://* ]]; do
    ((SECONDS < deadline)) || { echo "::error::The emulator set no alarm sound within 10 minutes of its start." >&2; exit 1; }
    sleep 2
  done
  # As the action does: past the lock screen, and no animations.
  adb -s "emulator-$port" shell input keyevent 82
  for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
    adb -s "emulator-$port" shell settings put global "$scale" 0.0
  done
}

# The emulator's Wi-Fi must reach the host, where the test camera runs (10.0.2.2:8554). In some
# boots it does not for the app: Android never validates the Wi-Fi (DNS to 10.0.2.3 refused), and
# the Wi-Fi network's own routing table holds no IPv4 route, only IPv6 ones (big run 51656579230:
# table 1016 of wlan0 with fec0::/64 and a default via fe80::2, nothing for 10.0.2.0/24). The app
# binds its camera socket to the Wi-Fi network (a fwmark with its netId), whose rule looks in that
# table and falls through to "unreachable": ENETUNREACH. A ping bound to wlan0 still gets replies
# there (it finds 10.0.2.0/24 on wlan0 in the main table), so the check asks the kernel the app's
# own question: `ip route get 10.0.2.2 mark <explicit bit + netId of the Wi-Fi>`.
# It is a precondition of the device, taken before any test: a boot without that route is booted
# again, which reruns no test (e2e/big-run/README.md, "A boot without a Wi-Fi path to the host").
# Prints "ok …", "failed …", or "unknown …" when the check itself could not run (then nothing is
# booted again: an unproven check must not cost boots). The ping goes along as information.
wifi_path() {
  local deadline=$((SECONDS + 60)) address="" netid="" mark route ping
  # Wi-Fi connects some seconds after the boot; give it a minute to get its address and network.
  while ((SECONDS < deadline)); do
    address=$(adb -s "emulator-$port" shell ip -4 -o addr show wlan0 2> /dev/null | tr -d '\r' | awk '{print $4}' | head -1)
    netid=$(adb -s "emulator-$port" shell dumpsys connectivity 2> /dev/null | tr -d '\r' |
      grep -oE 'NetworkAgentInfo\{network\{[0-9]+\} +handle\{[0-9]+\} +ni\{WIFI' | head -1 | sed -E 's/.*network\{([0-9]+)\}.*/\1/')
    [[ -n "$address" && -n "$netid" ]] && break
    sleep 2
  done
  [[ -n "$address" ]] || { echo "failed: wlan0 got no IPv4 address within 60 s"; return; }
  [[ -n "$netid" ]] || { echo "unknown: no Wi-Fi network in dumpsys connectivity (wlan0 $address)"; return; }
  mark=$(printf '0x%x' $((0x10000 + netid)))
  # A settle of up to 30 s for a network that has just come up; a route is there or not.
  deadline=$((SECONDS + 30))
  while :; do
    route=$(adb -s "emulator-$port" shell ip route get 10.0.2.2 mark "$mark" 2>&1 | tr -d '\r' | head -2 | tr '\n' ' ')
    [[ "$route" == *"dev wlan0"* ]] && break
    ((SECONDS < deadline)) || break
    sleep 3
  done
  ping=$(adb -s "emulator-$port" shell "ping -I wlan0 -c 2 -W 2 10.0.2.2 2>&1" 2>&1 | tr -d '\r' | grep -oE '[0-9]+ received|unreachable' | head -1)
  if [[ "$route" == *"dev wlan0"* ]]; then
    echo "ok: the Wi-Fi network $netid (mark $mark) routes 10.0.2.2 over wlan0 $address: ${route:0:120}(ping: ${ping:-no answer})"
  elif grep -qiE "unreachable|prohibit" <<< "$route"; then
    echo "failed: the Wi-Fi network $netid (mark $mark) has no route to 10.0.2.2: ${route:0:120}(ping: ${ping:-no answer})"
  else
    echo "unknown: the route lookup gave no answer to judge (network $netid, mark $mark): ${route:0:120}(ping: ${ping:-no answer})"
  fi
}

launch() {
  # EMULATOR_OPTIONS from e2e/emulator-audio.sh: a hidden window and sound, as on the pull
  # requests. Without it (a run outside the workflow), no window and no sound.
  local options
  read -r -a options <<< "${EMULATOR_OPTIONS:--no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim}"
  nohup "$sdk/emulator/emulator" -port "$port" -avd "$avd" "${options[@]}" \
    >> "${BIG_RUN_OUT:-big-run-out}/emulator.log" 2>&1 &
  emulator_pid=$!
  wait_boot
}

end_emulator() {
  adb -s "emulator-$port" emu kill > /dev/null 2>&1 || true
  local deadline=$((SECONDS + 60))
  while kill -0 "$emulator_pid" 2> /dev/null && ((SECONDS < deadline)); do sleep 1; done
  kill -9 "$emulator_pid" 2> /dev/null || true
  adb kill-server > /dev/null 2>&1 || true
}

# At most this many boots in all for one job (the first and two more). REBOOT_ON_NO_ROUTE=false
# (big-run.yml, env of the matrix job) boots once: a boot without the route is then an environment
# failure at once (the owner decided for the new boot, issue #361).
BOOTS=3
[[ "${REBOOT_ON_NO_ROUTE:-true}" == true ]] || BOOTS=1

start() {
  local api=$1 out=${BIG_RUN_OUT:-big-run-out} boot result
  echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules > /dev/null
  sudo udevadm control --reload-rules
  sudo udevadm trigger --name-match=kvm
  mkdir -p "$ANDROID_AVD_HOME" "$out"
  rm -f "$out/boots.txt" "$out/environment-failure"
  for boot in $(seq 1 "$BOOTS"); do
    # A fresh AVD for every boot, so that a second boot is as cold as the first.
    echo no | "$tools/avdmanager" create avd --force -n "$avd" --package "system-images;android-$api;google_apis;x86_64" > /dev/null
    # hw.mainKeys=no: a phone without keys for back and home, so Android shows its navigation bar.
    # An AVD without a device profile has the emulator's default, keys, and then the images of
    # Android 13 and 17 have no navigation bar at all (no inset at the bottom, NavigationUiTest has
    # nothing to check; big run 51206797252). Those of Android 15 and 16 showed one anyway, the
    # launcher's, which is why the pull requests do not notice. The device profiles of Android Studio
    # set it the same way.
    printf 'hw.cpu.ncore=2\nhw.mainKeys=no\n' >> "$HOME/.android/avd/$avd.avd/config.ini"
    launch
    result=$(wifi_path)
    echo "boot $boot: Wi-Fi path to the host: $result" | tee -a "$out/boots.txt"
    [[ "$result" == failed* ]] || break
    if ((boot == BOOTS)); then
      echo "environment failure: the emulator's Wi-Fi had no path to the host in $BOOTS boots" | tee "$out/environment-failure"
      echo "::error title=Environment failure::the emulator's Wi-Fi had no path to the host in $BOOTS boots; no test ran"
      describe
      exit 1
    fi
    echo "::warning title=Boot again::boot $boot: the emulator's Wi-Fi had no path to the host; booting again (a precondition, no test ran yet)"
    end_emulator
  done
  describe
}

describe() {
  echo "emulator: $(installed_revision "$sdk/emulator/package.xml")"
  echo "navigation: $(adb -s "emulator-$port" shell cmd overlay list | grep -E '^\[x\].*navbar' | tr -d '\r' | xargs), keys $(adb -s "emulator-$port" shell getprop qemu.hw.mainkeys | tr -d '\r')"
  echo "fingerprint: $(adb -s "emulator-$port" shell getprop ro.build.fingerprint | tr -d '\r')"
}

case "${1:-}" in
  install) install "${2:?api}" ;;
  start) start "${2:?api}" ;;
  wait-boot) wait_boot ;;
  wifi-path) wifi_path ;;
  describe) describe ;;
  stop) adb -s "emulator-$port" emu kill || true ;;
  *) echo "usage: $0 install|start <api> | wait-boot | wifi-path | describe | stop" >&2; exit 2 ;;
esac
