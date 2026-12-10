#!/usr/bin/env bash
# Build the Fire TV app and publish it as an over-the-air update.
# Run on the server host:  ./publish.sh "What changed"
set -euo pipefail
cd "$(dirname "$0")"
NOTES="${1:-}"
CODE=$(( 300000000 + ($(date -u +%s) - 1767225600) / 60 ))   # minutes since 2026-01-01, always increasing
NAME="1.$(date -u +%y.%m%d.%H%M)"
ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}" ./gradlew -q assembleDebug -PncVersionCode="$CODE" -PncVersionName="$NAME"
APK=app/build/outputs/apk/debug/app-debug.apk
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
SIZE=$(stat -c %s "$APK")
TMP=$(mktemp -d)
cp "$APK" "$TMP/nc-tv.apk"
python3 -c 'import json,sys; print(json.dumps({"version_code":int(sys.argv[1]),"version_name":sys.argv[2],"sha256":sys.argv[3],"size":int(sys.argv[4]),"notes":sys.argv[5]}))' \
  "$CODE" "$NAME" "$SHA" "$SIZE" "$NOTES" > "$TMP/latest.json"
sudo -n docker run --rm -v netflix-connect-data:/data -v "$TMP":/src:ro alpine:3.20 \
  sh -c 'mkdir -p /data/apk && cp /src/nc-tv.apk /data/apk/nc-tv.apk.new && mv /data/apk/nc-tv.apk.new /data/apk/nc-tv.apk && cp /src/latest.json /data/apk/latest.json && chown -R 10001:10001 /data/apk'
rm -rf "$TMP"
echo "Published v$NAME ($CODE) sha256=$SHA"
