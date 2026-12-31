#!/usr/bin/env bash
# Starts three fresh phones and waits until they are up. Run again, it throws the old ones away first.
set -euo pipefail
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p emulator-out
pkill -f qemu-system || true
pkill -f netsimd || true
sleep 3
adb="$ANDROID_HOME/platform-tools/adb"
"$adb" start-server
for i in 0 1 2; do
  nohup "$ANDROID_HOME/emulator/emulator" -avd "phone$i" -port $((5554 + 2 * i)) -memory 2048 -cores 2 \
    -no-window -skin 780x1688 -no-audio -no-boot-anim -no-snapshot -wipe-data -no-metrics -gpu swiftshader_indirect \
    > "emulator-out/emulator$i.txt" 2>&1 &
done
for n in $(seq 60); do
  up=0
  for i in 0 1 2; do
    [ "$(timeout 5 "$adb" -s "emulator-$((5554 + 2 * i))" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && up=$((up + 1)) || true
  done
  echo "$((n * 5))s: $up of 3 up"
  [ $up = 3 ] && sleep 45 && exit 0 # let first-boot work finish
  sleep 5
done
"$adb" devices -l
for i in 0 1 2; do
  echo "::error::phone$i: $(grep -v '^$' "emulator-out/emulator$i.txt" | tail -25 | cut -c1-200 | sed 's/%/%25/g' | awk '{printf "%s%%0A", $0}')"
done
exit 1
