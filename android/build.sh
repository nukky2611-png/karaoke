#!/usr/bin/env bash
# Builds and signs karaoke.apk with the Android SDK that is already on GitHub's machines.
# Needs: ANDROID_KEY (base64 PKCS12 signing key, from the repository secret), VERSION (a number)
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
BT="$(ls -d "$SDK"/build-tools/3[4-9].*.* | grep -vi rc | sort -V | tail -1)"
PLATFORM=""
for v in 35 36 34; do
  if [ -f "$SDK/platforms/android-$v/android.jar" ]; then PLATFORM="$SDK/platforms/android-$v/android.jar"; break; fi
done
[ -n "$PLATFORM" ] || { echo "No Android platform found in $SDK"; ls "$SDK/platforms"; exit 1; }
echo "Tools: $BT"
echo "Platform: $PLATFORM"

rm -rf out
mkdir -p out/gen out/classes out/dex

"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -o out/app.apk -I "$PLATFORM" --manifest AndroidManifest.xml --java out/gen \
  --min-sdk-version 26 --target-sdk-version 34 --version-code "$VERSION" --version-name "1.$VERSION" out/res.zip

find src out/gen -name '*.java' > out/sources.txt
javac -encoding UTF-8 -source 11 -target 11 -Xlint:-options -classpath "$PLATFORM" -d out/classes @out/sources.txt
find out/classes -name '*.class' -print0 | xargs -0 "$BT/d8" --release --min-api 26 --lib "$PLATFORM" --output out/dex
(cd out/dex && zip -q ../app.apk classes.dex)

"$BT/zipalign" -f -p 4 out/app.apk out/aligned.apk
KEY="$(mktemp)"
trap 'rm -f "$KEY"' EXIT
printf '%s' "$ANDROID_KEY" | tr -d '[:space:]' | base64 -d > "$KEY"
"$BT/apksigner" sign --ks "$KEY" --ks-type PKCS12 --ks-pass pass:karaoke --out out/karaoke.apk out/aligned.apk
"$BT/apksigner" verify --print-certs out/karaoke.apk
"$BT/aapt2" dump badging out/karaoke.apk | grep -E "^package|^sdkVersion|^targetSdk|^application-label:|^launchable"
ls -l out/karaoke.apk
