#!/bin/bash
# Sign a CI build (default: the latest fully green one, emulator test included) with the Alarm key, which never leaves
# /root/.config/alarm-android. Prints the signed APK's path. Usage: sign.sh [RUN_ID]
set -euo pipefail
REPO=Ari-Zerner/alarm-android
R=${1:-$(gh run list -R $REPO -L 1 --status success --json databaseId -q '.[0].databaseId')}
OUT=/root/.cache/alarm-android/$R; rm -rf "$OUT"; mkdir -p -m 700 "$OUT"
gh run download "$R" -R $REPO -n unsigned -D "$OUT/in" >/dev/null
zipalign -f -p 4 "$(ls "$OUT"/in/*.apk | head -1)" "$OUT/aligned.apk"
set -a; . /root/.config/alarm-android/keystore.env; set +a
apksigner sign --ks /root/.config/alarm-android/alarm.keystore --ks-key-alias alarm --ks-pass env:KEYSTORE_PASS --key-pass env:KEYSTORE_PASS \
  --out "$OUT/Alarm-$R.apk" "$OUT/aligned.apk"
unset KEYSTORE_PASS
apksigner verify "$OUT/Alarm-$R.apk"
echo "$OUT/Alarm-$R.apk"
