#!/bin/sh
set -eu
printf 'Hello from Winoid Linux ARM64!\n'
uname -m
. /etc/os-release
printf 'Distribution: %s\nHome: %s\n' "$PRETTY_NAME" "$HOME"
printf 'This file survives replacing this APE with the same ID.\n' > "$HOME/hello-linux.txt"
cat "$HOME/hello-linux.txt"
