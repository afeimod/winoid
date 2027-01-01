#!/bin/sh
# Shared by bundled and third-party Wine launchers.
if [ "${WINOID_RUNTIME_ABI:-}" = bionic-aarch64 ]; then
    . "${WINOID_WINE_APP:?}/bionic-graphics.sh"
    return
fi
frames=${WINOID_FRAME_DIR:-/run/winoid-gpu}
graphics=${WINOID_GRAPHICS_DIR:-/opt/winoid/graphics}
renderer=${WINOID_LINUX_RENDERER:-software}
if [ -f "$frames/wine-vulkan.conf" ]; then . "$frames/wine-vulkan.conf"; fi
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
if [ -n "${WINOID_WINE_DRIVER_LIBRARY_PATH:-}" ]; then
    export LD_LIBRARY_PATH="$WINOID_WINE_DRIVER_LIBRARY_PATH:${LD_LIBRARY_PATH:-}"
fi
if [ -z "$icd" ]; then
    case "$source" in
        software) icd="$PWD/lib/lvp_icd.json" ;;
        turnip) icd="$graphics/mesa/freedreno_icd.aarch64.json"; export TU_DEBUG="${TU_DEBUG:-noconform}" ;;
        system|custom|loader)
            icd=${VK_DRIVER_FILES:-${VK_ICD_FILENAMES:-}}
            # arm64-runner's Turnip default is not a system/custom selection.
            if [ "$icd" = "$graphics/mesa/freedreno_icd.aarch64.json" ]; then icd=; fi
            if [ -z "$icd" ] && [ "$source" != loader ]; then
                echo "WINOID_VULKAN_ROUTE=missing_${source}_icd; supply an ICD matching Wine's libc (Android Bionic drivers need a compatible bridge for glibc Wine)" >&2
                # Keep the requested route failed instead of discovering an
                # unrelated installed driver (including software ICDs).
                icd="$frames/missing-$source-icd.json"
            fi ;;
    esac
fi
if [ -n "$icd" ]; then export VK_DRIVER_FILES="$icd" VK_ICD_FILENAMES="$icd";
else unset VK_DRIVER_FILES VK_ICD_FILENAMES; fi
printf 'WINE_VULKAN_SOURCE=%s\n' "$source"
printf "WINE_VULKAN_ICD=%s\n" "$icd"
