#!/bin/sh
set -eu
cd "$LINBOX_ROOT"
case "$1" in --type=ppapi) export LINBOX_PPAPI=1 ;; esac
export LD_LIBRARY_PATH="$PWD/arm64"
exec "$PWD/arm64/qemu-arm" -B 0x1000000000 -L "$PWD/armhf" \
  -E LD_PRELOAD="$PWD/armhf/compat.so" -E LD_LIBRARY_PATH="$PWD/browser:$PWD/armhf/lib" \
  "$PWD/browser/linboxweb" "$@"
