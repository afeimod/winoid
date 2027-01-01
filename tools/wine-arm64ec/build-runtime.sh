#!/usr/bin/env bash
# Android Wine always uses the supplied LinBox Bionic ARM64EC recipe.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
case "${1:-arm64ec}" in
  arm64ec) if [ "$#" -gt 0 ]; then shift; fi ;;
  *) echo 'Only Bionic ARM64EC is supported by the Android runtime build.' >&2; exit 2 ;;
esac
exec python3 "$here/build-bionic.py" "$@"
