#!/bin/sh
# Wine audio stays independent of the graphics API and display backend.
set -eu
frames=${WINOID_AUDIO_DIR:-${WINOID_FRAME_DIR:-/run/winoid-gpu}}
export PULSE_RUNTIME_PATH="$frames/pulse"
export PULSE_STATE_PATH="$frames/pulse-state"
port=${WINOID_WINE_AUDIO_PORT:?Missing per-session audio port}
export PULSE_SERVER="tcp:127.0.0.1:$port"
export PULSE_COOKIE="$frames/pulse-cookie"
mkdir -p "$PULSE_RUNTIME_PATH" "$PULSE_STATE_PATH"
export PULSE_CLIENTCONFIG="$frames/pulse-client.conf"
printf 'autospawn = no\nenable-shm = no\nenable-memfd = no\n' > "$PULSE_CLIENTCONFIG"
if [ ! -p "$frames/audio.fifo" ]; then
    echo 'WINOID_AUDIO_ERROR=missing_pcm_consumer' >&2
    exit 69
fi
LD_LIBRARY_PATH="$PWD/audio/lib:$PWD/audio/modules:${LD_LIBRARY_PATH:-}" \
    ./audio/bin/pulseaudio --daemonize=no --exit-idle-time=-1 --use-pid-file=no \
    --disable-shm=yes --log-target=stderr --log-level="${WINOID_AUDIO_LOG_LEVEL:-warn}" -n \
    --dl-search-path="$PWD/audio/modules" \
    -L "module-pipe-sink sink_name=winoid file=$frames/audio.fifo format=s16le rate=48000 channels=2" \
    -L "module-native-protocol-tcp listen=127.0.0.1 port=$port auth-anonymous=true" \
    -L "module-native-protocol-unix socket=$PULSE_RUNTIME_PATH/native auth-anonymous=true" \
    > "$frames/audio.log" 2>&1 &
audio_pid=$!
application_pid=
cleanup() {
    if [ -n "$application_pid" ]; then kill "$application_pid" 2>/dev/null || true; fi
    kill "$audio_pid" 2>/dev/null || true
    wait "$audio_pid" 2>/dev/null || true
}
trap cleanup EXIT
trap 'exit 143' TERM HUP INT
attempt=0
while [ ! -S "$PULSE_RUNTIME_PATH/native" ]; do
    if ! kill -0 "$audio_pid" 2>/dev/null || [ "$attempt" -ge 100 ]; then
        cat "$frames/audio.log" >&2
        exit 69
    fi
    attempt=$((attempt + 1)); sleep .05
done
echo 'WINOID_AUDIO=pulse-pcm-48000-stereo'
exec 3<&0
"$@" <&3 3<&- &
application_pid=$!
exec 3<&-
code=0
wait "$application_pid" || code=$?
application_pid=
exit "$code"
