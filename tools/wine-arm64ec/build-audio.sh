#!/bin/bash
# Build the version-matched Unix audio driver without rebuilding PE modules.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
case ${WINE_FLAVOR:-wine} in
    wine) work=$root/build/wine-ec source=wine-11.0 ;;
    proton10) work=$root/build/proton10-ec source=proton10 ;;
    *) exit 2 ;;
esac
export PATH=/usr/lib/llvm-21/bin:/usr/lib/llvm-20/bin:$PATH
pkg-config --exists libpulse || { echo 'Install libpulse-dev and pulseaudio before building.' >&2; exit 1; }
obj=$work/obj-audio
mkdir -p "$obj"
if [ ! -f "$obj/Makefile" ]; then
    (cd "$obj" && CC=clang CFLAGS='-O2 -g0' LDFLAGS=-fuse-ld=bfd \
        "$work/$source/configure" --prefix=/opt/wine --libdir=/opt/wine/lib \
        --enable-archs=aarch64,arm64ec,i386 --with-mingw=clang --disable-tests --disable-win16 \
        --with-wine-tools="$work/obj-arm64ec-i386" --with-pulse \
        --without-freetype --without-fontconfig \
        --without-x --without-opengl --without-vulkan --without-wayland \
        --without-alsa --without-oss --without-cups --without-dbus --without-gstreamer \
        --without-sane --without-usb --without-v4l2 --without-pcap --without-krb5 \
        --without-gphoto --without-gnutls --without-netapi --without-udev)
fi
make -C "$obj" -s -j"${JOBS:-4}" dlls/winepulse.drv/all
install -m644 "$obj/dlls/winepulse.drv/winepulse.so" \
    "$work/install-arm64ec/opt/wine/lib/wine/aarch64-unix/winepulse.so"
for arch in aarch64 i386; do
    install -m644 "$obj/dlls/winepulse.drv/$arch-windows/winepulse.drv" \
        "$work/install-arm64ec/opt/wine/lib/wine/$arch-windows/winepulse.drv"
done
