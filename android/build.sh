#!/usr/bin/env bash
# Builds Berry Burst Radio for Android: build/BerryBurstRadio.apk (phones with Android 8 or newer).
#   cd android && nix-shell sdk.nix --run ./build.sh
# The signing key lives outside the repository: $BBR_KEYSTORE (default ~/.local/share/android-keys/
# berryburstradio.keystore, made on the first build, with its password in the .password file beside it).
# Keep it: updates must be signed with the same key.
set -euo pipefail
cd "$(dirname "$0")"
BT=$ANDROID_HOME/build-tools/35.0.0
JAR=$ANDROID_HOME/platforms/android-35/android.jar
VERSION_CODE=${VERSION_CODE:-2}
VERSION_NAME=${VERSION_NAME:-1.0.1}
KS=${BBR_KEYSTORE:-$HOME/.local/share/android-keys/berryburstradio.keystore}

./build-native.sh
rm -rf build/gen build/classes build/dex build/apk build/*.apk
mkdir -p build/gen build/classes build/dex build/apk/lib
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --java build/gen \
  --min-sdk-version 26 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -o build/unsigned.apk build/res.zip
javac -nowarn --release 11 -encoding UTF-8 -classpath "$JAR" \
  -d build/classes $(find src build/gen -name '*.java')
"$BT/d8" --release --min-api 26 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
cp -r build/lib/* build/apk/lib/
(cd build/dex && zip -q ../unsigned.apk classes.dex)
# Native libraries stored uncompressed, so Android can use them straight from the APK.
(cd build/apk && zip -q -0 -r ../unsigned.apk lib)
"$BT/zipalign" -f -P 16 4 build/unsigned.apk build/aligned.apk

if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"; chmod 700 "$(dirname "$KS")"
  PASS=$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9')
  (umask 077; echo "$PASS" > "$KS.password")
  keytool -genkeypair -keystore "$KS" -storepass "$PASS" -keypass "$PASS" \
    -alias berryburstradio -keyalg RSA -keysize 3072 -validity 10000 \
    -dname "CN=Berry Burst Radio for Android" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-key-alias berryburstradio \
  --ks-pass file:"$KS.password" --out build/BerryBurstRadio.apk build/aligned.apk
"$BT/apksigner" verify build/BerryBurstRadio.apk
echo "Built build/BerryBurstRadio.apk ($(du -h build/BerryBurstRadio.apk | cut -f1))"
