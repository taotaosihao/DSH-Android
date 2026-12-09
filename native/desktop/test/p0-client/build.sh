#!/bin/bash
set -u
NDK=$HOME/work/toolchains/android-ndk-r29
LLVM=$NDK/toolchains/llvm/prebuilt/linux-x86_64
API=29
PREFIX=$HOME/work/out/android-desktop
D=$HOME/work/src/p0-client
OUT=$HOME/work/out/p0-client
mkdir -p $D $OUT
export PATH=$PREFIX/bin:/usr/local/bin:$PATH

XDG=$HOME/work/src/anlabwc/subprojects/wlroots/subprojects/wayland-protocols/stable/xdg-shell/xdg-shell.xml
wayland-scanner client-header $XDG $D/xdg-shell-client-protocol.h
wayland-scanner private-code  $XDG $D/xdg-shell-protocol.c

# -Wl,-rpath,'$ORIGIN': find libwayland-client.so next to the binary. run-as does not preserve
# LD_LIBRARY_PATH, and pointing it at the app lib dir breaks the ARM translator.
$LLVM/bin/aarch64-linux-android$API-clang -O2 -o $OUT/p0-client \
  $D/p0-client.c $D/xdg-shell-protocol.c \
  -I$D -I$PREFIX/include -L$PREFIX/lib \
  -lwayland-client -lm -Wl,-rpath,\$ORIGIN
echo '=== built:'
ls -la $OUT/p0-client
$LLVM/bin/llvm-readelf -d $OUT/p0-client | grep -E 'RPATH|RUNPATH' || echo 'no rpath'
