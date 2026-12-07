#!/bin/bash
# LightChat build script.
# Tool locations can be overridden from the environment; the defaults point at
# this workspace's tool layout:
#   JDK17        Java 17 JDK home           (default /workspace/tools/jdk17)
#   ANDROID_SDK  Android tool root          (default /workspace/tools)
#                 build tools at $ANDROID_SDK/bt/android-14
#                 platform jar at $ANDROID_SDK/platform/android-$API/android.jar
#   API          android platform API level (default 34)
#   TARGET_SDK   manifest targetSdkVersion   (default 35)
#   KOTLINC_HOME kotlinc distribution       (default $ANDROID_SDK/kotlinc)
# NOTE ON KEYSTORES: the keystore generated below is a THROWAWAY DEBUG
# KEYSTORE with a public password ("lightchat"). It is for local test builds
# only. Release builds are signed with release/lightchat-release.keystore and
# must never use this one.
set -e

JDK17="${JDK17:-/workspace/tools/jdk17}"
ANDROID_SDK="${ANDROID_SDK:-/workspace/tools}"
API="${API:-34}"
KOTLINC_HOME="${KOTLINC_HOME:-$ANDROID_SDK/kotlinc}"

export JAVA_HOME="$JDK17"
export PATH="$JAVA_HOME/bin:$PATH"

BT="$ANDROID_SDK/bt/android-14"
AAPT2="$BT/aapt2"
D8="$BT/d8"
ZIPALIGN="$BT/zipalign"
APKSIGNER="$BT/apksigner"
ANDROID_JAR="$ANDROID_SDK/platform/android-$API/android.jar"
KOTLINC="$KOTLINC_HOME/bin/kotlinc"
STDLIB="$KOTLINC_HOME/lib/kotlin-stdlib.jar"
# the org.json jar: json.jar if present, else json-20231013.jar
JSON="$ANDROID_SDK/dl/json.jar"
[ -e "$JSON" ] || JSON="$ANDROID_SDK/dl/json-20231013.jar"
OKHTTP="$ANDROID_SDK/dl/okhttp-4.12.0.jar"
OKIO="$ANDROID_SDK/dl/okio-jvm-3.6.0.jar"

# P2-3: fail loudly naming the missing tool instead of a cryptic half-build.
for t in "$AAPT2" "$D8" "$ZIPALIGN" "$APKSIGNER" "$ANDROID_JAR" "$KOTLINC" "$STDLIB" "$JSON" "$OKHTTP" "$OKIO"; do
  if [ ! -e "$t" ]; then
    echo "MISSING TOOL: $t"
    echo "Set JDK17 / ANDROID_SDK / KOTLINC_HOME / API in the environment to point build.sh at your tool layout."
    exit 1
  fi
done
command -v java >/dev/null || { echo "MISSING TOOL: java (JDK17=$JDK17)"; exit 1; }
command -v jar >/dev/null || { echo "MISSING TOOL: jar (in the JDK bin)"; exit 1; }

REPO_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$REPO_DIR"

# P2-3: Models.kt BuildInfo is the single source of truth for the version.
VER_NAME="$(sed -n 's/.*VERSION_NAME = "\([^"]*\)".*/\1/p' src/bd/desertfox/lightchat/Models.kt | head -1)"
VER_CODE="$(sed -n 's/.*VERSION_CODE = \([0-9]*\).*/\1/p' src/bd/desertfox/lightchat/Models.kt | head -1)"
if [ -z "$VER_NAME" ] || [ -z "$VER_CODE" ]; then
  echo "MISSING TOOL: version — could not read VERSION_NAME / VERSION_CODE from src/bd/desertfox/lightchat/Models.kt"
  exit 1
fi

rm -rf build/classes build/gen build/app.jar build/res.zip build/classes.dex build/base.apk build/aligned.apk build/lightchat.apk
mkdir -p build/classes

echo "== aapt2 compile =="
$AAPT2 compile --dir res -o build/res.zip

echo "== aapt2 link =="
$AAPT2 link -o build/base.apk -I $ANDROID_JAR \
  --manifest AndroidManifest.xml build/res.zip \
  --min-sdk-version 24 --target-sdk-version ${TARGET_SDK:-35} \
  --version-code "$VER_CODE" --version-name "$VER_NAME" \
  --java build/gen

echo "== kotlinc =="
$KOTLINC -jvm-target 17 \
  -cp "$ANDROID_JAR:$JSON:$OKHTTP:$OKIO" \
  -d build/classes \
  src/bd/desertfox/lightchat/*.kt build/gen/bd/desertfox/lightchat/R.java > build/kotlinc.log 2>&1
if grep -q "error:" build/kotlinc.log; then
  echo "KOTLINC ERRORS:"; cat build/kotlinc.log; exit 1
fi
cat build/kotlinc.log

echo "== jar =="
jar cf build/app.jar -C build/classes .

echo "== d8 =="
$D8 --min-api 24 --lib $ANDROID_JAR --output build build/app.jar $STDLIB $OKHTTP $OKIO

echo "== package =="
cd build
python3 - <<'PY2'
import zipfile
z = zipfile.ZipFile('base.apk', 'a')
z.write('classes.dex', 'classes.dex')
z.close()
print('dex added')
PY2
$ZIPALIGN -f 4 base.apk aligned.apk
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -alias lightchat -keyalg RSA \
    -keysize 2048 -validity 10000 -storepass lightchat -keypass lightchat \
    -dname "CN=LightChat, OU=LightChat, O=DesertFox, L=Dhaka, C=BD"
fi
$APKSIGNER sign --ks debug.keystore --ks-pass pass:lightchat --key-pass pass:lightchat \
  --out lightchat.apk aligned.apk
$APKSIGNER verify lightchat.apk
ls -la lightchat.apk
md5sum lightchat.apk
