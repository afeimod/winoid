#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
if [ "${WINE_SKIP_RUNTIME_BUILD:-0}" != 1 ]; then
  bash "$here/build-runtime.sh" arm64ec
fi
exec python3 "$here/package-bionic.py"
