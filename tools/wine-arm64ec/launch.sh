#!/bin/sh
set -eu
# Keep all startup work visible, including registry migration and graphics probes.
export WINOID_WINE_LAUNCH_STAGES=1
stage() {
    printf 'WINOID_WINE_STAGE=%s\n' "$1"
    directory=${WINOID_FRAME_DIR:-/run/winoid-gpu}
    if [ -d "$directory" ]; then
        printf '%s\n' "$1" > "$directory/wine-stage.tmp.$$"
        mv -f "$directory/wine-stage.tmp.$$" "$directory/wine-stage"
    fi
}
trap 'code=$?; if [ "$code" -ne 0 ]; then stage failed; fi' 0
wine=${WINOID_WINE_LOADER:-$PWD/wine/lib/wine/aarch64-unix/wine}
if [ ! -x "$wine" ]; then wine="$PWD/wine/bin/wine"; fi
"$wine" --version
stage registry
# Keep the migration marker in the same registry as the overrides. A prefix
# restored without this update will import it again, including for custom args.
if ! "$wine" reg.exe query 'HKCU\Software\Winoid\Wine' /v DllOverridesV1 >/dev/null; then
    "$wine" reg.exe import dxvk.reg
    "$wine" reg.exe query 'HKCU\Software\Winoid\Wine' /v DllOverridesV1 >/dev/null
    echo 'WINOID_DLL_OVERRIDES=imported_v1'
fi
if [ "$#" -gt 0 ]; then stage ready; exec "$wine" "$@"; fi

# Check the ARM64 command processor before loading x64 FEX.
"$wine" cmd.exe /c echo WINE_CMD_OK
# Wine 11 only enumerates arbitrary virtual sizes from the Default desktop key.
"$wine" reg.exe add "HKCU\Software\Wine\Explorer\Desktops" /v Default /t REG_SZ /d "$WINE_DESKTOP" /f
# A verified GL path is independent of wfm's GDI window. A failed readback
# must not prevent file management or silently switch to another renderer.
result=failed
stage opengl
if timeout -k 3 30 "$wine" "$PWD/wgl.exe" >"$WINEPREFIX/wgl.log" 2>&1; then
    if [ "$WINOID_WINE_GL" = software ]; then
        result=software_passed
    elif [ "$WINOID_WINE_GL" = virgl ] && grep -qi '^WINOID_WGL_RENDERER=virgl' "$WINEPREFIX/wgl.log"; then
        result=virgl_passed
    elif [ "$WINOID_WINE_GL" = direct ] && grep -q '^WINOID_WGL_RENDERER=.' "$WINEPREFIX/wgl.log" &&
        ! grep -Eqi 'virgl|llvmpipe|softpipe|swrast' "$WINEPREFIX/wgl.log"; then
        result=direct_passed
    fi
fi
cat "$WINEPREFIX/wgl.log"
echo "WINOID_WGL=$result"
# A working WGL context says nothing about Win32 Vulkan presentation.
stage vulkan
if timeout -k 3 15 "$wine" "$PWD/vulkan-test.exe"; then
    echo 'WINOID_VULKAN=surface_passed'
else
    echo "WINOID_VULKAN=failed_$?"
fi
stage d3d
if timeout -k 3 30 "$wine" "$PWD/d3d9-test.exe"; then
    echo 'WINOID_D3D9=pixel_passed'
else
    echo "WINOID_D3D9=failed_$?"
fi
stage ready
if [ -f "$PWD/wfm.exe" ]; then
    echo 'WINE_PROGRAM=wfm.exe'
    exec "$wine" explorer.exe "/desktop=Winoid,$WINE_DESKTOP" "$PWD/wfm.exe"
fi
echo 'WINE_PROGRAM=explorer.exe'
exec "$wine" explorer.exe "/desktop=Winoid,$WINE_DESKTOP"
