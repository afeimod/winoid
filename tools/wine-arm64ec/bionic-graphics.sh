#!/system/bin/sh
# Bionic Mesa GLX/DRI3 and Vulkan share the selected X11-capable ICD.
prefix="${WINOID_BIONIC_ROOT:?}/usr"
frames=${WINOID_FRAME_DIR:?}
renderer=${WINOID_LINUX_RENDERER:-zink}
if [ -f "$frames/wine-vulkan.conf" ]; then . "$frames/wine-vulkan.conf"; fi
export LD_LIBRARY_PATH="${WINOID_BIONIC_LIBRARY_PATH:?}${WINOID_WINE_DRIVER_LIBRARY_PATH:+:$WINOID_WINE_DRIVER_LIBRARY_PATH}"
if [ -n "${WINOID_WINE_DRIVER_PRELOAD:-}" ]; then export LD_PRELOAD="$WINOID_WINE_DRIVER_PRELOAD"; fi
export LIBGL_DRIVERS_PATH="$prefix/lib/dri" GBM_BACKENDS_PATH="$prefix/lib/gbm"
export EGL_PLATFORM=x11
unset LIBGL_ALWAYS_SOFTWARE LIBGL_ALWAYS_INDIRECT MESA_LOADER_DRIVER_OVERRIDE GALLIUM_DRIVER
unset LIBGL_KOPPER_DISABLE LIBGL_KOPPER_DRI2 VTEST_SOCKET_NAME
export WINOID_WINE_GL=direct
transport=${WINOID_LINUX_GPU_TRANSPORT:-direct}
# Android GLES needs a desktop-GL transport for Wine's WGL entry points.
if [ "$renderer" = gles-system ]; then transport=virpipe; fi
if [ "$transport" = virpipe ] && [ "$renderer" != software ]; then
    export GALLIUM_DRIVER=virpipe LIBGL_ALWAYS_SOFTWARE=1 WINOID_WINE_GL=virgl
    export VTEST_SOCKET_NAME="$frames/gpu.sock"
else
case "$renderer" in
    software) export GALLIUM_DRIVER=softpipe LIBGL_ALWAYS_SOFTWARE=1 WINOID_WINE_GL=software ;;
    android|android-compat) export GALLIUM_DRIVER=freedreno MESA_LOADER_DRIVER_OVERRIDE=kgsl ;;
    auto|zink|gles-system|zink-system|zink-custom)
        export GALLIUM_DRIVER=zink MESA_LOADER_DRIVER_OVERRIDE=zink LIBGL_KOPPER_DRI2=true ;;
    *) echo "Unsupported Bionic Wine renderer: $renderer" >&2; return 64 ;;
esac
fi
if [ "$renderer" = android-compat ]; then
    export MESA_GL_VERSION_OVERRIDE=3.3 MESA_GLSL_VERSION_OVERRIDE=330
fi
source=${WINOID_WINE_VULKAN_SOURCE:-${WINOID_WINE_VULKAN:-renderer}}
if [ "$source" = renderer ]; then
    case "$renderer" in
        software) source=software ;;
        gles-system|zink-system) source=system ;;
        zink-custom) source=custom ;;
        *) source=turnip ;;
    esac
fi
icd=${WINOID_WINE_VULKAN_ICD:-}
if [ -z "$icd" ]; then
    case "$source" in
        turnip)
            for candidate in "$prefix"/share/vulkan/icd.d/*freedreno*.json; do
                if [ -f "$candidate" ]; then icd=$candidate; break; fi
            done
            if [ -z "$icd" ]; then icd="$frames/missing-turnip-icd.json"; fi ;;
        loader) ;;
        *) icd="$frames/missing-$source-icd.json" ;;
    esac
fi
if [ -n "$icd" ]; then export VK_DRIVER_FILES="$icd" VK_ICD_FILENAMES="$icd";
else unset VK_DRIVER_FILES VK_ICD_FILENAMES; fi
export VK_LOADER_DEBUG="${VK_LOADER_DEBUG:-error}"
printf 'WINE_GL_TRANSPORT=%s\nWINE_GALLIUM_DRIVER=%s\nWINE_VULKAN_SOURCE=%s\nWINE_VULKAN_ICD=%s\n' \
    "$WINOID_WINE_GL" "$GALLIUM_DRIVER" "$source" "${icd:-loader}"
