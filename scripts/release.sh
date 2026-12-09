#!/usr/bin/env bash
# Builds the release APK and signs it with the release key.
#
# The keys live outside the repository, in $SHUTTERBUDDY_KEYS (default ~/.config/shutterbuddy):
#   keystore.properties  storeFile, storePassword, keyAlias, keyPassword of the release key
#   old-debug.keystore   the key the first builds (0.3 and older) were signed with
#   lineage.bin          proof that the release key replaces the old one (APK signature v3
#                        key rotation), so installs of 0.3 update without losing their data
set -euo pipefail
cd "$(dirname "$0")/.."
KEYS="${SHUTTERBUDDY_KEYS:-$HOME/.config/shutterbuddy}"
SDK="$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null || true)"
SDK="${SDK:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
prop() { sed -n "s/^$1=//p" "$KEYS/keystore.properties"; }

./gradlew --no-daemon -q assembleRelease
VERSION="$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)"
IN=app/build/outputs/apk/release/app-release-unsigned.apk
OUT="app/build/outputs/apk/release/ShutterBuddy-$VERSION.apk"

"$BT/apksigner" sign \
  --ks "$KEYS/old-debug.keystore" --ks-pass pass:android --ks-key-alias androiddebugkey \
  --next-signer --ks "$(prop storeFile)" --ks-pass "pass:$(prop storePassword)" --ks-key-alias "$(prop keyAlias)" \
  --lineage "$KEYS/lineage.bin" --rotation-min-sdk-version 28 \
  --out "$OUT" "$IN"
"$BT/apksigner" verify --min-sdk-version 29 "$OUT"
echo "$OUT"
