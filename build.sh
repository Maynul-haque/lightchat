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

# Item 7 (fork): every tool location can be overridden so CI can point the
# same script at its own layout; the defaults stay this workspace's.
BT="${BUILD_TOOLS:-$ANDROID_SDK/bt/android-14}"
AAPT2="$BT/aapt2"
D8="$BT/d8"
ZIPALIGN="$BT/zipalign"
APKSIGNER="$BT/apksigner"
ANDROID_JAR="${ANDROID_JAR:-$ANDROID_SDK/platform/android-$API/android.jar}"
KOTLINC="$KOTLINC_HOME/bin/kotlinc"
STDLIB="${STDLIB:-$KOTLINC_HOME/lib/kotlin-stdlib.jar}"
# the org.json jar: json.jar if present, else json-20231013.jar
JSON="${JSON:-}"
if [ -z "$JSON" ]; then
  JSON="$ANDROID_SDK/dl/json.jar"
  [ -e "$JSON" ] || JSON="$ANDROID_SDK/dl/json-20231013.jar"
fi
OKHTTP="${OKHTTP:-$ANDROID_SDK/dl/okhttp-4.12.0.jar}"
OKIO="${OKIO:-$ANDROID_SDK/dl/okio-jvm-3.6.0.jar}"

# P2-3: fail loudly naming the missing tool instead of a cryptic half-build.
for t in "$AAPT2" "$D8" "$ZIPALIGN" "$APKSIGNER" "$ANDROID_JAR" "$KOTLINC" "$STDLIB" "$JSON" "$OKHTTP" "$OKIO"; do
  if [ ! -e "$t" ]; then
    echo "MISSING TOOL: $t"
    echo "Set JDK17 / ANDROID_SDK / KOTLINC_HOME / API in the environment to point build.sh at your tool layout."
    exit 1
  fi
done
command -v java >/dev/null || { echo "MISSING TOOL: java (JDK17=$JDK17)"; exit 1; }
# Item 9 (fork): androidx RecyclerView vendored as plain jars under
# $ANDROID_SDK/dl/ax. The first build downloads the AARs/jars from Google
# Maven and extracts classes.jar + the default-locale res/values once;
# later builds reuse them. Library drawables and translations are dead
# weight for this app, so only res/values is kept.
GM="${AX_MAVEN:-https://dl.google.com/android/maven2}"
AX_DIR="$ANDROID_SDK/dl/ax"
mkdir -p "$AX_DIR"
for spec in "recyclerview:1.2.1" "core:1.3.1" "customview:1.0.0"; do
  n="${spec%%:*}"; v="${spec##*:}"
  if [ ! -e "$AX_DIR/$n.jar" ]; then
    echo "== fetch androidx $n $v =="
    curl -fsSL -o "$AX_DIR/$n.aar" "$GM/androidx/$n/$v/$n-$v.aar" \
      || { echo "MISSING TOOL: androidx $n-$v AAR (download failed; set AX_MAVEN to a reachable mirror)"; exit 1; }
    python3 - "$AX_DIR" "$n" <<'PYAX'
import zipfile, os, sys
d, n = sys.argv[1], sys.argv[2]
z = zipfile.ZipFile(os.path.join(d, n + ".aar"))
z.extract("classes.jar", d)
os.replace(os.path.join(d, "classes.jar"), os.path.join(d, n + ".jar"))
rd = os.path.join(d, n + "-res", "res", "values")
os.makedirs(rd, exist_ok=True)
for x in z.namelist():
    if x.startswith("res/values/") and not x.endswith("/") and "/" not in x[len("res/values/"):]:
        with open(os.path.join(rd, os.path.basename(x)), "wb") as fh:
            fh.write(z.read(x))
PYAX
  fi
done
for spec in "collection:1.0.0" "annotation:1.1.0"; do
  n="${spec%%:*}"; v="${spec##*:}"
  if [ ! -e "$AX_DIR/$n.jar" ]; then
    curl -fsSL -o "$AX_DIR/$n.jar" "$GM/androidx/$n/$v/$n-$v.jar" \
      || { echo "MISSING TOOL: androidx $n-$v jar (download failed)"; exit 1; }
  fi
done
AXCP="$AX_DIR/recyclerview.jar:$AX_DIR/core.jar:$AX_DIR/customview.jar:$AX_DIR/collection.jar:$AX_DIR/annotation.jar"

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

# Item 9 (fork): the androidx libs carry their own attrs/styleables —
# compile each res/values dir and link it together with the app res.
AX_RESZIPS=""
for d in "$AX_DIR"/*-res/res; do
  [ -d "$d" ] || continue
  lib="$(basename "$(dirname "$d")" -res)"
  z="build/ax-res-$lib.zip"
  $AAPT2 compile --dir "$d" -o "$z"
  AX_RESZIPS="$AX_RESZIPS $z"
done

echo "== aapt2 link =="
$AAPT2 link -o build/base.apk -I $ANDROID_JAR \
  --manifest AndroidManifest.xml build/res.zip $AX_RESZIPS \
  --min-sdk-version 24 --target-sdk-version ${TARGET_SDK:-35} \
  --version-code "$VER_CODE" --version-name "$VER_NAME" \
  --java build/gen

# Item 9 (fork): androidx classes reference their own package's R (e.g.
# androidx.recyclerview.R.styleable.RecyclerView). The merged app R holds
# every merged entry, so emit one per-lib copy under its real package.
echo "== androidx R =="
for p in androidx.recyclerview androidx.core androidx.customview androidx.collection androidx.annotation; do
  pd="build/gen/$(echo "$p" | tr '.' '/')"
  mkdir -p "$pd"
  sed "s/^package bd\.desertfox\.lightchat;/package $p;/" build/gen/bd/desertfox/lightchat/R.java > "$pd/R.java"
done

echo "== kotlinc =="
$KOTLINC -jvm-target 17 \
  -cp "$ANDROID_JAR:$JSON:$OKHTTP:$OKIO:$AXCP" \
  -d build/classes \
  src/bd/desertfox/lightchat/*.kt build/gen/bd/desertfox/lightchat/R.java build/gen/androidx/*/R.java > build/kotlinc.log 2>&1
if grep -q "error:" build/kotlinc.log; then
  echo "KOTLINC ERRORS:"; cat build/kotlinc.log; exit 1
fi
cat build/kotlinc.log

# Item 9 (fork): kotlinc only READS .java sources for symbol resolution, it
# never emits their .class files. The R classes (app + per-androidx-package)
# must exist in the dex at runtime — the androidx library code loads its own
# R$styleable. Compile them with javac into the same classes dir.
echo "== javac R =="
$JAVA_HOME/bin/javac -nowarn -classpath $ANDROID_JAR -d build/classes \
  build/gen/bd/desertfox/lightchat/R.java build/gen/androidx/*/R.java \
  > build/javac.log 2>&1 || { echo "JAVAC ERRORS:"; cat build/javac.log; exit 1; }

echo "== jar =="
jar cf build/app.jar -C build/classes .

echo "== d8 =="
# Item 9 (fork): dex only the androidx classes the app actually reaches
# (constant-pool closure from the compiled app classes) — the full
# androidx.core jar would add ~1 MB of dead dex for classes never called.
echo "== slim androidx =="
python3 - "$AX_DIR" <<'PYAXSLIM'
import zipfile, re, os, sys
ax = sys.argv[1]
def classrefs(data):
    return set(m.group().decode() for m in re.finditer(rb"androidx/[A-Za-z0-9_/$]+", data))
def jar_classes(jar):
    z = zipfile.ZipFile(jar)
    return {n[:-6]: z.read(n) for n in z.namelist() if n.endswith(".class")}
universe = {}
for n in ["recyclerview", "core", "customview"]:
    universe.update(jar_classes(os.path.join(ax, n + ".jar")))
app = jar_classes("build/app.jar")
refs = set()
for data in app.values():
    for r in classrefs(data):
        if r in universe: refs.add(r)
seen = set(); frontier = list(refs)
while frontier:
    c = frontier.pop()
    if c in seen or c not in universe: continue
    seen.add(c)
    for r in classrefs(universe[c]):
        if r in universe and r not in seen: frontier.append(r)
leak = [c for c in seen for r in classrefs(universe[c]) if r in universe and r not in seen]
if leak: raise SystemExit("slim closure broken: " + ", ".join(leak[:5]))
print("slim androidx: kept %d of %d classes" % (len(seen), len(universe)))
for n in ["recyclerview", "core", "customview"]:
    z = zipfile.ZipFile(os.path.join(ax, n + ".jar"))
    with zipfile.ZipFile(os.path.join(ax, n + "-slim.jar"), "w", zipfile.ZIP_DEFLATED) as o:
        for nm in z.namelist():
            if nm.endswith(".class"):
                if nm[:-6] in seen: o.writestr(nm, z.read(nm))
            else: o.writestr(nm, z.read(nm))
PYAXSLIM

$D8 --min-api 24 --lib $ANDROID_JAR --output build build/app.jar $STDLIB $OKHTTP $OKIO \
  $AX_DIR/recyclerview-slim.jar $AX_DIR/core-slim.jar $AX_DIR/customview-slim.jar \
  $AX_DIR/collection.jar $AX_DIR/annotation.jar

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
