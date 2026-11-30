#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
MISC_DIR="$(cd "$PROJECT_DIR/../.." && pwd)"
ANDROID_DIR="$MISC_DIR/Android"
NDK_DIR="$ANDROID_DIR/ndk"
LIBJPEG_SRC="$ANDROID_DIR/libjpeg"
LIBJPEG_BUILD="$ANDROID_DIR/libjpeg-armv6"

CC="$NDK_DIR/toolchains/arm-linux-androideabi-4.9/prebuilt/linux-x86_64/bin/arm-linux-androideabi-gcc"
AR="$NDK_DIR/toolchains/arm-linux-androideabi-4.9/prebuilt/linux-x86_64/bin/arm-linux-androideabi-ar"
STRIP="$NDK_DIR/toolchains/arm-linux-androideabi-4.9/prebuilt/linux-x86_64/bin/arm-linux-androideabi-strip"
SYSROOT="$NDK_DIR/platforms/android-14/arch-arm"

CFLAGS=(
  "--sysroot=$SYSROOT"
  "-isystem" "$NDK_DIR/sysroot/usr/include"
  "-isystem" "$NDK_DIR/sysroot/usr/include/arm-linux-androideabi"
  "-D__ANDROID_API__=10"
  "-march=armv6"
  "-mtune=arm1136jf-s"
  "-marm"
  "-fomit-frame-pointer"
  "-msoft-float"
  "-O3"
  "-fPIC"
)

# 1. Build libjpeg.a (decoder-only) for armeabi if not already built
if [ ! -f "$LIBJPEG_BUILD/libjpeg.a" ] || [ ! -f "$LIBJPEG_BUILD/.noenc_v1" ]; then
  rm -rf "$LIBJPEG_BUILD"
  mkdir -p "$LIBJPEG_BUILD/obj"

  cat > "$LIBJPEG_BUILD/jconfig.h" <<'EOF'
#define HAVE_PROTOTYPES 1
#define HAVE_UNSIGNED_CHAR 1
#define HAVE_UNSIGNED_SHORT 1
#define HAVE_STDDEF_H 1
#define HAVE_STDLIB_H 1
#define NO_GETENV 1
EOF

  LIBJPEG_SRCS=(
    jaricom.c jcomapi.c jdapimin.c
    jdapistd.c jdarith.c jdatasrc.c jdcoefct.c jdcolor.c
    jddctmgr.c jdhuff.c jdinput.c jdmainct.c jdmarker.c jdmaster.c
    jdmerge.c jdpostct.c jdsample.c jdtrans.c jerror.c
    jidctflt.c jidctfst.c jidctint.c jquant1.c
    jquant2.c jutils.c jmemmgr.c jmemnobs.c
  )

  for f in "${LIBJPEG_SRCS[@]}"; do
    "$CC" "${CFLAGS[@]}" -I"$LIBJPEG_BUILD" -I"$LIBJPEG_SRC" \
      -c "$LIBJPEG_SRC/$f" -o "$LIBJPEG_BUILD/obj/${f%.c}.o"
  done

  "$AR" rcs "$LIBJPEG_BUILD/libjpeg.a" "$LIBJPEG_BUILD"/obj/*.o
  touch "$LIBJPEG_BUILD/.noenc_v1"
fi

# 2. Build liblutproc.so
OUT_SO="$PROJECT_DIR/lib/armeabi/liblutproc.so"
mkdir -p "$(dirname "$OUT_SO")"

"$CC" "${CFLAGS[@]}" -std=c99 -shared \
  -I"$LIBJPEG_BUILD" -I"$LIBJPEG_SRC" \
  "$PROJECT_DIR/jni/lutproc.c" \
  "$LIBJPEG_BUILD/libjpeg.a" \
  -ldl \
  -Wl,-soname,liblutproc.so \
  -o "$OUT_SO"

"$STRIP" --strip-unneeded "$OUT_SO"
echo "Built native: $OUT_SO"
