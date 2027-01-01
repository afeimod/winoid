#!/bin/sh
set -eu
cd "$(dirname "$0")"
export WINEPREFIX="$HOME/.winoid-wine-arm64ec" WINEDEBUG="${WINEDEBUG:-fixme-all}"
if [ -n "$(printenv WINOID_WINE_PREFIX || true)" ]; then export WINEPREFIX="$WINOID_WINE_PREFIX"; fi
export FONTCONFIG_FILE="$PWD/fonts.conf" WINEDLLOVERRIDES='mscoree,mshtml,winemenubuilder.exe='
export LD_LIBRARY_PATH="$PWD/lib:${LD_LIBRARY_PATH:-/opt/winoid/graphics/lib}:$PWD/arm64"
if [ -x "$PWD/audio/bin/pulseaudio" ]; then export LD_LIBRARY_PATH="$LD_LIBRARY_PATH:$PWD/audio/lib"; fi
frames=${WINOID_FRAME_DIR:-/run/winoid-gpu}
graphics=${WINOID_GRAPHICS_DIR:-/opt/winoid/graphics}
# Read the same launch snapshot as the Wine loader before choosing GL/Vulkan.
if [ -f "${WINOID_WINE_CONFIG:-}" ]; then . "$WINOID_WINE_CONFIG"; fi
if [ -f "$frames/wine-vulkan.conf" ]; then . "$frames/wine-vulkan.conf"; fi
mkdir -p "$frames/dxvk" "$HOME/.cache/dxvk"
export DXVK_LOG_PATH="$frames/dxvk" DXVK_STATE_CACHE_PATH="$HOME/.cache/dxvk"
renderer=${WINOID_LINUX_RENDERER:-software}
if [ "$renderer" = auto ]; then renderer=zink; fi
export WINOID_LINUX_RENDERER="$renderer"
# GL and Vulkan use independent entry points. VirGL only carries GL commands.
export EGL_PLATFORM=x11
case "$renderer" in
    software) transport=software ;;
    android|android-compat|zink|gles-system|zink-system|zink-custom)
        case "${WINOID_LINUX_GPU_TRANSPORT:-}" in
            direct) transport=direct ;;
            virpipe) transport=virgl ;;
            *) if [ "${GALLIUM_DRIVER:-}" = virpipe ]; then transport=virgl; else transport=direct; fi ;;
        esac ;;
    *) echo "Unsupported Wine renderer: $renderer" >&2; exit 64 ;;
esac
export WINOID_WINE_GL="$transport"
case "$transport" in
    direct)
        unset LIBGL_ALWAYS_SOFTWARE VTEST_SOCKET_NAME
        export LD_LIBRARY_PATH="$graphics/mesa/lib:$LD_LIBRARY_PATH"
        export LIBGL_DRIVERS_PATH="$graphics/mesa/lib/dri" GBM_BACKENDS_PATH="$graphics/mesa/lib/gbm"
        export DRIRC_CONFIGDIR="$graphics/mesa/drirc.d" __EGL_VENDOR_LIBRARY_FILENAMES="$graphics/mesa/egl.json"
        if [ "$renderer" = zink ] || [ "$renderer" = zink-system ] || [ "$renderer" = zink-custom ]; then
            export MESA_LOADER_DRIVER_OVERRIDE=zink GALLIUM_DRIVER=zink LIBGL_KOPPER_DRI2=true
        elif [ "$renderer" = gles-system ]; then
            # Use the package's EGL loader/vendor configuration for this ABI.
            unset MESA_LOADER_DRIVER_OVERRIDE GALLIUM_DRIVER __EGL_VENDOR_LIBRARY_FILENAMES
        else
            unset GALLIUM_DRIVER
            export MESA_LOADER_DRIVER_OVERRIDE=kgsl WINOID_WINE_PBUFFER=1 EGL_PLATFORM=surfaceless
            if [ "$renderer" = android-compat ]; then
                export MESA_GL_VERSION_OVERRIDE=3.3 MESA_GLSL_VERSION_OVERRIDE=330
            else
                unset MESA_GL_VERSION_OVERRIDE MESA_GLSL_VERSION_OVERRIDE
            fi
        fi ;;
    software|virgl)
        export LIBGL_ALWAYS_SOFTWARE=1 LIBGL_DRIVERS_PATH="$graphics/lib"
        export __EGL_VENDOR_LIBRARY_FILENAMES="$graphics/egl.json"
        if [ "$transport" = software ]; then
            export GALLIUM_DRIVER=llvmpipe
            unset VTEST_SOCKET_NAME
        else
            export VTEST_SOCKET_NAME="$frames/gpu.sock" GALLIUM_DRIVER=virpipe
            if [ ! -S "$VTEST_SOCKET_NAME" ]; then
                echo 'WINOID_WINE_GL_SERVICE=unavailable (GDI and Vulkan may still run)' >&2
            fi
            # Turnip requires newer xcb-present and xcb-dri3. Keep the virpipe
            # EGL/Gallium libraries first for GL while supplying these XCB ABIs.
            mkdir -p "$frames/wsi"
            for lib in "$graphics"/mesa/lib/libxcb*.so.*; do ln -sf "$lib" "$frames/wsi/"; done
            export LD_LIBRARY_PATH="$frames/wsi:$LD_LIBRARY_PATH:$graphics/mesa/lib"
            if [ "$renderer" != zink ]; then export MESA_GL_VERSION_OVERRIDE=3.3 MESA_GLSL_VERSION_OVERRIDE=330; fi
        fi ;;
esac
# Only the private Xvfb needs CPU presentation. The Android X11 server can
# expose DRI3; do not force every Vulkan game through XPutImage there.
presentation=${WINOID_LINUX_PRESENTATION:-x11}
if [ "$presentation" = native ]; then export MESA_VK_WSI_DEBUG=sw; fi
vulkan_setup="$(printenv WINOID_WINE_GLOBAL || true)/vulkan.sh"
if [ ! -f "$vulkan_setup" ]; then vulkan_setup="$PWD/vulkan.sh"; fi
. "$vulkan_setup"
printf 'WINE_GL_TRANSPORT=%s\n' "$transport"
printf 'WINE_PRESENTATION=%s\nWINE_RENDERER=%s\n' "$presentation" "$renderer"
case "$presentation" in
    x11)
        export DISPLAY="${DISPLAY:-:13}" WINE_DESKTOP="${WINOID_WINE_DESKTOP:-1024x720}"
        if [ -x ./audio.sh ]; then exec ./audio.sh ./launch.sh "$@"; fi
        exec ./launch.sh "$@" ;;
    native)
        export WINOID_WINE_CAPTURE=1
        if [ "$#" -lt 2 ] || [ ! -f "$frames/frames" ]; then
            echo 'Wine 缺少原生显示缓冲区或分辨率。' >&2; exit 64
        fi
        # LinuxApeRuntime appends width and height after any manifest arguments.
        count=$(($# - 2))
        while [ "$count" -gt 0 ]; do arg=$1; shift; set -- "$@" "$arg"; count=$((count - 1)); done
        width=$1 height=$2; shift 2
        unset DISPLAY
        export LINBOX_XKB="$PWD/share/X11/xkb" WINE_DESKTOP="${width}x${height}"
        if [ -x ./audio.sh ]; then exec ./audio.sh ./arm64/display "$frames" "$width" "$height" --fixed-size "$PWD/launch.sh" "$@"; fi
        exec ./arm64/display "$frames" "$width" "$height" --fixed-size "$PWD/launch.sh" "$@" ;;
    *) echo "Invalid Wine display: $presentation" >&2; exit 64 ;;
esac
