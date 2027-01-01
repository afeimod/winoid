#!/bin/bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
probes=$1 obj=$2 variant=$3
mkdir -p "$probes"
cd "$probes"

probe() {
    local name=$1 target=$2 machine=$3
    shift 3
    {
        printf 'LIBRARY kernel32.dll\nEXPORTS\n'
        if [ "$machine" = i386 ]; then
            printf ' %s\n' GetStdHandle@4 WriteFile@20 ExitProcess@4 CreateThread@24 Sleep@4 SuspendThread@4 ResumeThread@4 WaitForSingleObject@8 CloseHandle@4
        else
            printf ' %s\n' GetStdHandle WriteFile ExitProcess
        fi
    } > "$name.def"
    llvm-dlltool -m "$machine" -k -d "$name.def" -l "$name.lib"
    clang -target "$target-windows" -O1 -fno-stack-protector -nostdlib -fuse-ld=lld \
        -Wl,/subsystem:console,/entry:mainCRTStartup "$here/probe.c" "$name.lib" "$@" -o "$name.exe"
}
probe i386 i686 i386
clang -target i686-windows -O1 -fno-stack-protector -nostdlib -fuse-ld=lld \
    -Wl,/subsystem:console,/entry:mainCRTStartup "$here/threads.c" i386.lib -o threads.exe
probe x64 x86_64 i386:x86-64
if [ "$variant" = arm64ec ]; then
    make -s -C "$obj" dlls/winecrt0/arm64ec-windows/arm64ec.o
    probe arm64ec arm64ec arm64ec "$obj/dlls/winecrt0/arm64ec-windows/arm64ec.o"
fi
