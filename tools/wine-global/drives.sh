#!/bin/sh
# Only the dosdevices entries are links. Never copy, move or remove their targets.
set -eu
mkdir -p "$WINEPREFIX/dosdevices"
link_drive() {
    drive=$1 target=$2
    link="$WINEPREFIX/dosdevices/$drive:"
    if [ -L "$link" ]; then
        [ "$(readlink "$link")" = "$target" ] && return 0
        rm -- "$link"
    elif [ -e "$link" ]; then
        printf 'Wine drive %s: already contains data; refusing to replace it.\n' "$drive" >&2
        return 73
    fi
    ln -s -- "$target" "$link"
    printf 'WINOID_WINE_DRIVE=%s:%s\n' "$drive" "$target"
}
if [ -n "${WINOID_WINE_DOWNLOAD:-}" ]; then link_drive d "$WINOID_WINE_DOWNLOAD"; fi
if [ -n "${WINOID_WINE_EXAGEAR:-}" ]; then link_drive e "$WINOID_WINE_EXAGEAR"; fi
