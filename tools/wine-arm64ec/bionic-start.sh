#!/system/bin/sh
set -eu
cd "$(dirname "$0")"
root=${WINOID_BIONIC_ROOT:?Missing Android Bionic runtime}
prefix="$root/usr"
frames=${WINOID_LINUX_SESSION_DIR:?Missing Wine session}
export WINOID_FRAME_DIR="$frames" WINOID_WINE_APP="$PWD" WINOID_WINE_GL=direct
export WINOID_WINE_GLOBAL=${WINOID_WINE_GLOBAL_HOST:?Missing Wine configuration}
export WINOID_WINE_CONFIG="$frames/wine-global.conf"
export DXVK_LOG_PATH="$frames/dxvk" DXVK_STATE_CACHE_PATH="$HOME/.cache/dxvk"
mkdir -p "$DXVK_LOG_PATH" "$DXVK_STATE_CACHE_PATH"
export PATH="$PWD/.winoid-wine/bin:$prefix/bin:/system/bin"
export WINOID_WINE_LOADER="$PWD/.winoid-wine/bin/wine"
export WINOID_WINE_SHELL=${WINOID_WINE_SHELL:-/system/bin/sh}
export WINESERVER="$prefix/opt/bin/wineserver"
WINELOADER="$prefix/opt/lib/wine/aarch64-unix/wine"
if [ ! -x "$WINELOADER" ]; then WINELOADER="$prefix/opt/bin/wine"; fi
export WINELOADER
flavor=$(sed -n 's/.*"flavor": "\([^" ]*\)".*/\1/p' bionic-runtime.json)
export WINEPREFIX="$HOME/.winoid-$flavor-bionic-arm64ec" WINEDEBUG="${WINEDEBUG:-fixme-all}"
# wineserver cannot start until its configuration directory exists. On a cold
# launch it otherwise races the loader's mkdir and exits before initialization.
mkdir -p "$WINEPREFIX"
export WINOID_WINE_DOWNLOAD="${WINOID_WINE_DOWNLOAD_HOST:-}"
export WINOID_WINE_EXAGEAR="${WINOID_WINE_EXAGEAR_HOST:-}"
export WINEESYNC=0 WINEFSYNC=0
export WINOID_BIONIC_LIBRARY_PATH="${WINOID_LINUX_NATIVE}:$prefix/lib:$prefix/lib/pulseaudio:$prefix/opt/lib/wine/aarch64-unix"
export LD_LIBRARY_PATH="$WINOID_BIONIC_LIBRARY_PATH"
export XDG_DATA_DIRS="$prefix/share" XKB_CONFIG_ROOT="$prefix/share/X11/xkb"
export GST_PLUGIN_SYSTEM_PATH_1_0="$prefix/lib/gstreamer-1.0"
export GST_PLUGIN_SCANNER_1_0="$prefix/libexec/gstreamer-1.0/gst-plugin-scanner"
export GIO_EXTRA_MODULES="$prefix/lib/gio/modules" FONTCONFIG_PATH="$prefix/etc/fonts"
export WINOID_BIONIC_FONTCONFIG="$frames/fonts.conf"
printf '<?xml version="1.0"?><!DOCTYPE fontconfig SYSTEM "fonts.dtd"><fontconfig><dir>%s/fonts</dir><dir>%s/fonts</dir><dir>%s/share/fonts</dir><cachedir>%s/fontconfig</cachedir></fontconfig>\n' \
    "$WINOID_WINE_GLOBAL" "$PWD" "$prefix" "$HOME/.cache" > "$WINOID_BIONIC_FONTCONFIG"
. "$WINOID_WINE_CONFIG"
export WINEDLLOVERRIDES="$WINOID_WINE_OVERRIDES"
export LANG="$WINOID_WINE_LOCALE" LC_ALL="$WINOID_WINE_LOCALE"
. ./bionic-graphics.sh
export WINE_DESKTOP="${WINOID_WINE_DESKTOP:-1024x720}" DISPLAY="${DISPLAY:-:13}"
export PULSE_RUNTIME_PATH="$frames/pulse" PULSE_STATE_PATH="$frames/pulse-state"
export PULSE_COOKIE="$frames/pulse-cookie" PULSE_CLIENTCONFIG="$frames/pulse-client.conf"
mkdir -p "$PULSE_RUNTIME_PATH" "$PULSE_STATE_PATH"
printf 'autospawn = no\nenable-shm = no\nenable-memfd = no\n' > "$PULSE_CLIENTCONFIG"
export PULSE_SERVER="unix:$PULSE_RUNTIME_PATH/native"
"$WINESERVER" -f > "$frames/wineserver.log" 2>&1 &
server_pid=$!
"$prefix/bin/pulseaudio" --daemonize=no --exit-idle-time=-1 --use-pid-file=no --disable-shm=yes \
    --log-target=stderr -n -L module-sles-sink \
    -L "module-native-protocol-unix socket=$PULSE_RUNTIME_PATH/native auth-anonymous=true" \
    > "$frames/audio.log" 2>&1 &
audio_pid=$!
cleanup() {
    "$WINESERVER" -k 2>/dev/null || true
    kill "$audio_pid" "$server_pid" 2>/dev/null || true
    wait "$audio_pid" 2>/dev/null || true
    wait "$server_pid" 2>/dev/null || true
}
trap cleanup EXIT
trap 'exit 143' TERM HUP INT
attempt=0
while [ ! -S "$PULSE_RUNTIME_PATH/native" ]; do
    if ! kill -0 "$audio_pid" 2>/dev/null || [ "$attempt" -ge 100 ]; then
        cat "$frames/audio.log" >&2; exit 69
    fi
    attempt=$((attempt + 1)); sleep .05
done
printf 'WINE_GL_TRANSPORT=%s\nWINE_VULKAN_ICD=%s\nWINOID_AUDIO=bionic-sles\n' "$WINOID_WINE_GL" "${VK_DRIVER_FILES:-loader}"
presentation=${WINOID_LINUX_PRESENTATION:-x11}
printf 'WINE_PRESENTATION=%s\n' "$presentation"
case "$presentation" in
    x11) set -- "$WINOID_WINE_SHELL" ./launch.sh "$@" ;;
    native)
        if [ "$#" -lt 2 ] || [ ! -f "$frames/frames" ]; then
            echo 'Wine 缺少原生显示缓冲区或分辨率。' >&2; exit 64
        fi
        count=$(($# - 2))
        while [ "$count" -gt 0 ]; do arg=$1; shift; set -- "$@" "$arg"; count=$((count - 1)); done
        width=$1 height=$2; shift 2
        export WINE_DESKTOP="${width}x${height}" WINOID_WINE_CAPTURE=1
        set -- "$prefix/bin/winoid-wine-display" "$frames" "$width" "$height" --fixed-size "$WINOID_WINE_SHELL" "$PWD/launch.sh" "$@" ;;
    *) echo "Invalid Wine display: $presentation" >&2; exit 64 ;;
esac
exec 3<&0
"$@" <&3 3<&- &
program_pid=$!
exec 3<&-
code=0
wait "$program_pid" || code=$?
exit "$code"
