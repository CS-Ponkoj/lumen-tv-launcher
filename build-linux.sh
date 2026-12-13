#!/bin/sh
# Builds Lumen on Linux without Gradle. Output: build/lumen.apk
#
# Environment (all optional):
#   ANDROID_SDK   Android SDK root            (default: ~/Android/Sdk)
#   BUILD_TOOLS   build-tools version         (default: 34.0.0)
#   PLATFORM      platform to compile against (default: android-34)
#   JAVA_HOME     a JDK 17+                   (default: javac on PATH)
#   KEYSTORE      signing keystore            (default: debug.keystore, created on first run)
#   KS_PASS       keystore password           (default: android)
#   KS_ALIAS      key alias                   (default: lumen)
set -e
cd "$(dirname "$0")"

SDK="${ANDROID_SDK:-$HOME/Android/Sdk}"
BT="$SDK/build-tools/${BUILD_TOOLS:-34.0.0}"
JAR="$SDK/platforms/${PLATFORM:-android-34}/android.jar"
KEYSTORE="${KEYSTORE:-debug.keystore}"
KS_PASS="${KS_PASS:-android}"
KS_ALIAS="${KS_ALIAS:-lumen}"
[ -n "$JAVA_HOME" ] && PATH="$JAVA_HOME/bin:$PATH"

for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$JAR"; do
  [ -e "$f" ] || { echo "missing: $f" >&2; exit 1; }
done
command -v javac >/dev/null || { echo "javac not found: set JAVA_HOME to a JDK 17+" >&2; exit 1; }

# Fail if user-facing text has crept back into the Java code.
[ -x tools/check-strings.sh ] && tools/check-strings.sh

rm -rf build && mkdir -p build/classes build/dex

"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/unsigned.apk -I "$JAR" --manifest AndroidManifest.xml build/res.zip --java build/gen

javac -encoding UTF-8 -nowarn -source 8 -target 8 -bootclasspath "$JAR:$BT/core-lambda-stubs.jar" \
  -d build/classes $(find src build/gen -name '*.java') 2>&1 | grep -v -E '^warning: \[options\]|^[0-9]+ warnings?$' || true
[ -n "$(find build/classes -name '*.class' | head -1)" ] || { echo "javac failed" >&2; exit 1; }

"$BT/d8" --min-api 28 --release --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
(cd build/dex && jar uf ../unsigned.apk classes.dex)

"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
[ -f "$KEYSTORE" ] || keytool -genkeypair -keystore "$KEYSTORE" -alias "$KS_ALIAS" \
  -keyalg RSA -keysize 2048 -validity 10000 -storepass "$KS_PASS" -keypass "$KS_PASS" \
  -dname "CN=Lumen debug" >/dev/null 2>&1
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$KS_ALIAS" --ks-pass "pass:$KS_PASS" \
  --out build/lumen.apk build/aligned.apk
ls -l build/lumen.apk
