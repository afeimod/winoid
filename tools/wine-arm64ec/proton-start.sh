#!/bin/sh
set -eu
export WINOID_WINE_PREFIX="$HOME/.winoid-proton10-arm64ec"
export WINOID_X11_GLX=1
exec "$(dirname "$0")/start.sh" "$@"
