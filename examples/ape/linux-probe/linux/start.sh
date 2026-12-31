#!/bin/sh
set -eu
. /etc/os-release
printf 'LINUX_DISTRIBUTION=%s\n' "$PRETTY_NAME"
printf 'LINUX_ARCH='; uname -m
printf 'LINUX_PACKAGE_TOOLS=\n'; command -v apt dpkg
printf 'WINEPREFIX=%s\nFEX_ROOTFS=%s\n' "$WINEPREFIX" "$FEX_ROOTFS"
export EGL_PLATFORM=surfaceless
exec /app/bin/egl-probe
