#!/usr/bin/env bash
# The emulator of the big run (e2e/big-run/README.md), on a Linux runner of GitHub Actions.
#
#   emulator.sh install <api>   installs the emulator and the system image of images.txt, pinned
#   emulator.sh start <api>     creates the AVD and starts the emulator, waits until it has booted
#   emulator.sh wait-boot       waits until Android has booted (also after `adb reboot`)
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
  curl -fsSL --retry 3 -o "$3" "$1"
  echo "$2  $3" | sha1sum -c --quiet || { echo "::error::$1 does not have the pinned SHA-1 $2" >&2; exit 1; }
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
  "$tools/sdkmanager" --install emulator platform-tools > /dev/null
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
  "$tools/sdkmanager" --install "$package" > /dev/null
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

start() {
  local api=$1
  echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules > /dev/null
  sudo udevadm control --reload-rules
  sudo udevadm trigger --name-match=kvm
  mkdir -p "$ANDROID_AVD_HOME"
  echo no | "$tools/avdmanager" create avd --force -n "$avd" --package "system-images;android-$api;google_apis;x86_64" > /dev/null
  # hw.mainKeys=no: a phone without keys for back and home, so Android shows its navigation bar.
  # An AVD without a device profile has the emulator's default, keys, and then the images of
  # Android 13 and 17 have no navigation bar at all (no inset at the bottom, NavigationUiTest has
  # nothing to check; big run 51206797252). Those of Android 15 and 16 showed one anyway, the
  # launcher's, which is why the pull requests do not notice. The device profiles of Android Studio
  # set it the same way.
  printf 'hw.cpu.ncore=2\nhw.mainKeys=no\n' >> "$HOME/.android/avd/$avd.avd/config.ini"
  mkdir -p "${BIG_RUN_OUT:-big-run-out}"
  # EMULATOR_OPTIONS from e2e/emulator-audio.sh: a hidden window and sound, as on the pull
  # requests. Without it (a run outside the workflow), no window and no sound.
  local options
  read -r -a options <<< "${EMULATOR_OPTIONS:--no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim}"
  nohup "$sdk/emulator/emulator" -port "$port" -avd "$avd" "${options[@]}" \
    > "${BIG_RUN_OUT:-big-run-out}/emulator.log" 2>&1 &
  wait_boot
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
  describe) describe ;;
  stop) adb -s "emulator-$port" emu kill || true ;;
  *) echo "usage: $0 install|start <api> | wait-boot | describe | stop" >&2; exit 2 ;;
esac
