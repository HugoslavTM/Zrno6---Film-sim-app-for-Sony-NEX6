#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"
MISC_DIR="$(cd "$PROJECT_DIR/../.." && pwd)"
ANDROID_DIR="$MISC_DIR/Android"
JDK_BIN="$ANDROID_DIR/jdk/bin"
SDK_DIR="$ANDROID_DIR/sdk"
ANDROID_JAR="$SDK_DIR/platforms/android-10/android.jar"
BUILD_TOOLS="$SDK_DIR/build-tools/30.0.3"
STUBS_JAR="$ANDROID_DIR/openmemories-stubs.jar"
KEYSTORE="$ANDROID_DIR/debug.keystore"
FRAMEWORK_SRC="$PROJECT_DIR/../OpenMemories-Framework/framework/src/main/java"

BUILD_DIR="$PROJECT_DIR/build"
GEN_DIR="$BUILD_DIR/gen"
CLASSES_DIR="$BUILD_DIR/classes"
DEX_DIR="$BUILD_DIR/dex"
APK_UNALIGNED="$BUILD_DIR/app-unaligned.apk"
APK_ALIGNED="$BUILD_DIR/app-aligned.apk"
APK_OUT="$PROJECT_DIR/zrno6.apk"

# 0. Build native liblutproc.so if missing or lutproc.c is newer
if [ ! -f "$PROJECT_DIR/lib/armeabi/liblutproc.so" ] || [ "$PROJECT_DIR/jni/lutproc.c" -nt "$PROJECT_DIR/lib/armeabi/liblutproc.so" ]; then
  bash "$PROJECT_DIR/jni/build_native.sh"
fi

rm -rf "$BUILD_DIR" "$APK_OUT"
mkdir -p "$GEN_DIR" "$CLASSES_DIR" "$DEX_DIR"

# 1. Compile resources + assets and generate R.java
"$BUILD_TOOLS/aapt" package -f -m \
  -J "$GEN_DIR" \
  -M "$PROJECT_DIR/AndroidManifest.xml" \
  -S "$PROJECT_DIR/res" \
  -A "$PROJECT_DIR/assets" \
  -I "$ANDROID_JAR" \
  -F "$APK_UNALIGNED"

# 2. Compile needed OpenMemories-Framework classes + app Java sources (stubs on compile classpath ONLY!)
find "$PROJECT_DIR/src" "$GEN_DIR" -name '*.java' > "$BUILD_DIR/sources.txt"
echo "$FRAMEWORK_SRC/com/github/ma1co/openmemories/framework/DeviceInfo.java" >> "$BUILD_DIR/sources.txt"
echo "$FRAMEWORK_SRC/com/github/ma1co/openmemories/framework/DisplayManager.java" >> "$BUILD_DIR/sources.txt"
echo "$FRAMEWORK_SRC/com/github/ma1co/openmemories/util/BiMap.java" >> "$BUILD_DIR/sources.txt"

"$JDK_BIN/javac" -source 1.7 -target 1.7 \
  -bootclasspath "$ANDROID_JAR" \
  -classpath "$STUBS_JAR" \
  -d "$CLASSES_DIR" \
  @"$BUILD_DIR/sources.txt"

# 3. Convert class files to classes.dex (API 10)
CLASS_FILES=()
while IFS= read -r -d '' f; do
  CLASS_FILES+=("$f")
done < <(find "$CLASSES_DIR" -name '*.class' -print0)

"$BUILD_TOOLS/d8" \
  --min-api 10 \
  --lib "$ANDROID_JAR" \
  --output "$DEX_DIR" \
  "${CLASS_FILES[@]}"

# 4. Package classes.dex and lib/armeabi/liblutproc.so into APK
(cd "$DEX_DIR" && "$BUILD_TOOLS/aapt" add "$APK_UNALIGNED" classes.dex)
(cd "$PROJECT_DIR" && "$BUILD_TOOLS/aapt" add "$APK_UNALIGNED" lib/armeabi/liblutproc.so)

# 5. Zipalign
"$BUILD_TOOLS/zipalign" -f 4 "$APK_UNALIGNED" "$APK_ALIGNED"

# 6. Sign with v1 JAR signature (required by Android 2.3.7)
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias androiddebugkey \
  --ks-pass pass:android \
  --key-pass pass:android \
  --v1-signing-enabled true \
  --v2-signing-enabled false \
  --v3-signing-enabled false \
  --out "$APK_OUT" \
  "$APK_ALIGNED"

echo "Built: $APK_OUT"
