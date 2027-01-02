#!/bin/sh
set -eu
loader=$1
shift
if [ "$(printenv WINOID_WINE_APPLYING || true)" = 1 ]; then exec "$loader" "$@"; fi
global=$(printenv WINOID_WINE_GLOBAL || true)
configuration=$(printenv WINOID_WINE_CONFIG || true)
if [ ! -f "$configuration" ]; then exec "$loader" "$@"; fi
. "$configuration"
if [ -f "$global/vulkan.sh" ]; then . "$global/vulkan.sh"; fi
export LANG="$WINOID_WINE_LOCALE" LC_ALL="$WINOID_WINE_LOCALE"
if [ "${WINOID_RUNTIME_ABI:-}" = bionic-aarch64 ]; then unset LOCPATH;
else export LOCPATH="$global/locales"; fi
export LANGUAGE=$(printf '%s' "$WINOID_WINE_LOCALE" | cut -d. -f1)
export HODLL="$WINOID_WINE_CPU" HOLLD="$WINOID_WINE_CPU" HODLL64=libarm64ecfex.dll
export WINEDLLOVERRIDES="$WINOID_WINE_OVERRIDES"
if [ -z "$(printenv WINEPREFIX || true)" ]; then export WINEPREFIX="$HOME/wine"; fi
if [ "$WINOID_WINE_FONTS" = 1 ]; then export FONTCONFIG_FILE="${WINOID_BIONIC_FONTCONFIG:-$global/fonts.conf}"; fi
if [ "$#" -gt 0 ]; then
    case "$1" in --version|--help) exec "$loader" "$@" ;; esac
fi
mkdir -p "$WINEPREFIX"
stage() {
    printf 'WINOID_WINE_STAGE=%s\n' "$1" >&2
    # Prefix setup can emit more than the diagnostic log tail between polls.
    progress="${WINOID_FRAME_DIR:-/run/winoid-gpu}/wine-stage"
    if [ -d "$(dirname "$progress")" ]; then
        printf '%s\n' "$1" > "$progress.tmp.$$"
        mv -f "$progress.tmp.$$" "$progress"
    fi
}
trap 'code=$?; if [ "$code" -ne 0 ]; then stage failed; fi' 0
# Wine must create dosdevices itself on first boot, including mandatory C:/Z:.
# Older launchers left an empty dosdevices directory behind. Wine only creates
# C:/Z: when mkdir(dosdevices) succeeds, so repair missing entries without
# replacing any existing mapping or touching the external drives.
if [ -d "$WINEPREFIX/dosdevices" ]; then
    if [ ! -e "$WINEPREFIX/dosdevices/c:" ] && [ ! -L "$WINEPREFIX/dosdevices/c:" ]; then
        mkdir -p "$WINEPREFIX/drive_c"
        ln -s ../drive_c "$WINEPREFIX/dosdevices/c:"
    fi
    if [ ! -e "$WINEPREFIX/dosdevices/z:" ] && [ ! -L "$WINEPREFIX/dosdevices/z:" ]; then
        ln -s / "$WINEPREFIX/dosdevices/z:"
    fi
fi
state="$WINEPREFIX/.winoid-global"
mkdir -p "$state"
if [ "$(cat "$state/applied" 2>/dev/null || true)" != "$WINOID_WINE_REVISION" ] ||
    [ ! -d "$WINEPREFIX/dosdevices/c:/windows" ]; then
    exec 9>"$state/lock"
    if ! flock -n 0 <&9; then
        echo 'Wine 全局配置正在更新，请停止当前会话后重试。' >&2
        exit 75
    fi
    rm -f "$state/applied"
    configure_wine() { "$loader" "$@" 9>&-; }
    export WINOID_WINE_APPLYING=1
    if [ ! -f "$WINEPREFIX/system.reg" ] || [ ! -d "$WINEPREFIX/dosdevices/c:/windows" ]; then
        stage prefix
        # Registry files may still be buffered by wineserver when this returns;
        # validate a real builtin process instead of racing system.reg on disk.
        configure_wine wineboot.exe -i
        configure_wine cmd.exe /c echo WINOID_PREFIX_READY
        if [ ! -d "$WINEPREFIX/dosdevices/c:/windows" ]; then
            echo 'Wine prefix initialization did not create C:/windows.' >&2
            exit 70
        fi
        "${WINOID_WINE_SHELL:-/bin/sh}" "$global/drives.sh"
    fi
    stage components
    # Prefixes created by the old audio-disabled builds lack the PE driver.
    # Install both sides of WinMM's WoW64 route on upgrade as well as first boot.
    for layout in "$(dirname "$loader")/.." "$(dirname "$loader")/../lib/wine"; do
        for mapping in aarch64:system32 i386:syswow64; do
            source="$layout/${mapping%:*}-windows/winepulse.drv"
            target="$WINEPREFIX/drive_c/windows/${mapping#*:}/winepulse.drv"
            if [ -f "$source" ] && [ ! -e "$target" ]; then
                mkdir -p "$(dirname "$target")"
                cp "$source" "$target"
            fi
        done
    done
    app=${WINOID_WINE_APP:-/app}
    if [ -f "$app/TestD3D.exe" ] && [ ! -e "$WINEPREFIX/drive_c/Winoid-Tools" ]; then
        ln -s "$app" "$WINEPREFIX/drive_c/Winoid-Tools"
    fi
    if [ -f "$state/files" ]; then
        while IFS= read -r relative; do
            target="$WINEPREFIX/drive_c/windows/$relative"
            rm -f "$target"
            if [ -f "$state/original/$relative" ] || [ -L "$state/original/$relative" ]; then
                mkdir -p "$(dirname "$target")"
                cp -a "$state/original/$relative" "$target"
            fi
        done < "$state/files"
    fi
    : > "$state/files"
    install_component() {
        directory=$1
        [ -d "$directory" ] || return 0
        for source in "$directory"/system32/*.dll "$directory"/syswow64/*.dll; do
            [ -f "$source" ] || continue
            relative=$(basename "$(dirname "$source")")/$(basename "$source")
            target="$WINEPREFIX/drive_c/windows/$relative"
            original="$state/original/$relative"
            mkdir -p "$(dirname "$target")" "$(dirname "$original")"
            if [ ! -e "$original.saved" ]; then
                if [ -e "$target" ] || [ -L "$target" ]; then cp -a "$target" "$original"; fi
                : > "$original.saved"
            fi
            printf '%s\n' "$relative" >> "$state/files"
            rm -f "$target"
            cp "$source" "$target"
        done
    }
    install_component "$global/components/$WINOID_WINE_GRAPHICS/$WINOID_WINE_D3D_VERSION"
    install_component "$global/components/vkd3d/$WINOID_WINE_VKD3D"
    if [ "$WINOID_WINE_TRANSLATOR" != builtin ]; then
        install_component "$global/components/fexcore/$WINOID_WINE_FEX_VERSION"
    fi
    if [ "$WINOID_WINE_TRANSLATOR" = wowbox64 ]; then
        install_component "$global/components/wowbox64/$WINOID_WINE_TRANSLATOR_VERSION"
    fi
    stage registry
    # Apply the supplied overrides to third-party Wine launchers too. Keep the
    # registry marker so later user edits survive subsequent configuration changes.
    if [ -f "$global/dxvk.reg" ] && ! configure_wine reg.exe query 'HKCU\Software\Winoid\Wine' /v DllOverridesV1 >/dev/null 2>&1; then
        configure_wine reg.exe import "$global/dxvk.reg"
        configure_wine reg.exe query 'HKCU\Software\Winoid\Wine' /v DllOverridesV1 >/dev/null
        echo 'WINOID_DLL_OVERRIDES=imported_v1'
    fi
    configure_wine reg.exe add 'HKLM\Software\Microsoft\Wow64\x86' /ve /t REG_SZ /d "$WINOID_WINE_CPU" /f
    configure_wine reg.exe add 'HKLM\Software\Microsoft\Wow64\amd64' /ve /t REG_SZ /d libarm64ecfex.dll /f
    if [ "$WINOID_WINE_FONTS" = 1 ]; then
        stage fonts
        mkdir -p "$WINEPREFIX/drive_c/windows/Fonts"
        cp "$global/fonts/TerminalCJK.ttf" "$WINEPREFIX/drive_c/windows/Fonts/"
        : > "$state/fonts-applied"
        for face in SimSun 'MS Shell Dlg' 'MS Shell Dlg 2' 'Microsoft YaHei'; do
            configure_wine reg.exe add 'HKCU\Software\Wine\Fonts\Replacements' /v "$face" /t REG_SZ /d "$WINOID_WINE_FONT_FAMILY" /f
        done
    elif [ -f "$state/fonts-applied" ]; then
        rm -f "$WINEPREFIX/drive_c/windows/Fonts/TerminalCJK.ttf"
        for face in SimSun 'MS Shell Dlg' 'MS Shell Dlg 2' 'Microsoft YaHei'; do
            configure_wine reg.exe delete 'HKCU\Software\Wine\Fonts\Replacements' /v "$face" /f >/dev/null 2>&1 || true
        done
        rm -f "$state/fonts-applied"
    fi
    printf '%s\n' "$WINOID_WINE_REVISION" > "$state/applied"
    unset WINOID_WINE_APPLYING
    flock -u 0 <&9
    exec 9>&-
fi
"${WINOID_WINE_SHELL:-/bin/sh}" "$global/drives.sh"
if [ "${WINOID_WINE_LAUNCH_STAGES:-0}" != 1 ]; then stage ready; fi
printf 'WINOID_WINE_GLOBAL=%s\nWINOID_WINE_LOCALE=%s\nWINOID_WINE_TRANSLATOR=%s\n' "$WINOID_WINE_REVISION" "$LANG" "$WINOID_WINE_TRANSLATOR"
exec "$loader" "$@"
