#!/bin/sh
set -eu
cd "$(dirname "$0")"
export LINBOX_ROOT="$PWD" LINBOX_CHILD="$PWD/child.sh"
unset LD_PRELOAD NODE_OPTIONS ELECTRON_RUN_AS_NODE LINBOX_WIDTH LINBOX_HEIGHT
export LD_LIBRARY_PATH="$PWD/arm64"
export LINBOX_XKB="$PWD/share/X11/xkb"
export FONTCONFIG_FILE="$PWD/fonts.conf" XLOCALEDIR="$PWD/share/X11/locale"
export ALSA_PLUGIN_DIR="$PWD/armhf/alsa-lib" ALSA_CONFIG_PATH="$PWD/alsa.conf"
export XDG_CONFIG_HOME="$HOME/.config" XDG_CACHE_HOME="$HOME/.cache"
export GSETTINGS_BACKEND=memory NO_AT_BRIDGE=1
mkdir -p "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME" "$HOME/.local/share"
frames=${WINOID_FRAME_DIR:-/run/winoid-gpu}
presentation=${WINOID_LINUX_PRESENTATION:-x11}
case "$presentation" in
  x11) export DISPLAY="${DISPLAY:-:13}" ;;
  native)
    if [ "$#" != 2 ] || [ ! -f "$frames/frames" ]; then
      echo 'Linbox Web 无法连接 Winoid 原生显示，请检查主程序版本和启动日志。' >&2
      exit 64
    fi
    unset DISPLAY
    export LINBOX_WIDTH="$1" LINBOX_HEIGHT="$2"
    ;;
  *) echo 'Invalid Linbox Web display mode' >&2; exit 64 ;;
esac
export WINOID_LINUX_PRESENTATION="$presentation"
echo "LINBOX_PRESENTATION=$presentation"
echo 'Linbox Web · ARMHF · Chromium 沙箱未启用，请只打开可信内容。'
# Use the bundled ARMHF EGL client with either display. The swrast loader
# selects virpipe, which sends GL commands to the separate ARM64 GPU service.
unset MESA_LOADER_DRIVER_OVERRIDE MESA_GL_VERSION_OVERRIDE MESA_GLSL_VERSION_OVERRIDE \
  LIBGL_DRIVERS_PATH __EGL_VENDOR_LIBRARY_FILENAMES VK_DRIVER_FILES VK_ICD_FILENAMES \
  GBM_BACKENDS_PATH DRIRC_CONFIGDIR TU_DEBUG VTEST_SOCKET_NAME EGL_PLATFORM \
  GALLIUM_DRIVER LIBGL_ALWAYS_SOFTWARE
if [ "${WINOID_LINUX_RENDERER:-}" = software ]; then
  echo 'LINBOX_GL=CPU'
  set -- --disable-gpu --in-process-gpu
elif [ -S "$frames/gpu.sock" ]; then
  export VTEST_SOCKET_NAME="$frames/gpu.sock" EGL_PLATFORM=x11
  export LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=virpipe
  export LIBGL_DRIVERS_PATH="$PWD/armhf/lib/dri" __EGL_VENDOR_LIBRARY_FILENAMES="$PWD/armhf/egl.json"
  echo "LINBOX_GL=virpipe -> ${WINOID_LINUX_RENDERER:-auto}"
  set -- --enable-logging=stderr --use-gl=egl --ignore-gpu-blocklist --enable-gpu-rasterization --enable-oop-rasterization --disable-gpu-watchdog
else
  echo 'Linbox Web 无法连接 GPU 服务，请切换 GPU 驱动或手动选择 CPU 兼容。' >&2
  exit 69
fi
set -- --no-sandbox --no-zygote \
  --disable-dev-shm-usage --disable-software-rasterizer --disable-background-networking \
  --force-device-scale-factor=1 --lang=zh-CN "$@"
if [ "$presentation" = native ]; then
  exec ./arm64/display "$frames" "$LINBOX_WIDTH" "$LINBOX_HEIGHT" "$LINBOX_CHILD" "$@"
fi
exec "$LINBOX_CHILD" "$@"
