#!/usr/bin/env bash
# DSH-Android Linux desktop native layer: libdesktop-jni.so (anlabwc embedded on an Android Surface).
#
# Usage:  native/desktop/build.sh
#
# Environment:
#   NDK      Android NDK r29 root          (default: $WORK/android-ndk-r29)
#   WORK     scratch dir for sources       (default: <repo>/../toolchains)
#   OUT      output dir                    (default: $WORK/out/android-desktop)
#   API      Android min API level         (default: 29)
#   ANLABWC  path to the anlabwc source    (default: $WORK/src/anlabwc)
#
# P0 deliverable (docs/ARLINUX.md): a libdesktop-jni.so that links anlabwc's embed API
# (include/anlabwc-embed.h -> anlabwc_run) and hands it an ANativeWindow from Kotlin.
#
# Until ANLABWC points at a real checkout this script builds the JNI shim alone, which links but
# reports "anlabwc-not-linked" at runtime: enough to prove the boundary, not to show a window.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
WORK="${WORK:-$(cd "$REPO/.." && pwd)/toolchains}"
NDK="${NDK:-$WORK/android-ndk-r29}"
OUT="${OUT:-$WORK/out/android-desktop}"
API="${API:-29}"
ANLABWC="${ANLABWC:-$WORK/src/anlabwc}"

TRIPLE="aarch64-linux-android"
NDK_LLVM="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
SYSROOT="$NDK_LLVM/sysroot"
CC="$NDK_LLVM/bin/${TRIPLE}${API}-clang"
CXX="$NDK_LLVM/bin/${TRIPLE}${API}-clang++"

[ -x "$CXX" ] || { echo "NDK clang++ not found under $NDK" >&2; exit 1; }
mkdir -p "$OUT"

log() { printf '\n==> %s\n' "$*"; }

log "desktop-jni"

# anlabwc is optional here: without it the shim still builds, so the boundary can be tested.
EXTRA_INCS=()
EXTRA_LIBS=()
if [ -d "$ANLABWC/include" ]; then
  log "anlabwc found at $ANLABWC"
  EXTRA_INCS+=("-I$ANLABWC/include")
else
  log "anlabwc not found (set ANLABWC=...): building the shim without it"
fi

# shellcheck disable=SC2086
"$CXX" -std=c++17 -shared -fPIC -O2 \
  -I"$HERE/include" \
  "${EXTRA_INCS[@]}" \
  "$HERE/desktop-jni.cc" \
  -o "$OUT/libdesktop-jni.so" \
  -llog -landroid "${EXTRA_LIBS[@]}"

log "built $OUT/libdesktop-jni.so"
llvm-readelf -d "$OUT/libdesktop-jni.so" | grep NEEDED || true
