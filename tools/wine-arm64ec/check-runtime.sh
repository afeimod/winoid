#!/bin/bash
# Check the staged or extracted runtime. Run under Xvfb for execution tests.
set -euo pipefail
export PATH=/usr/lib/llvm-21/bin:/usr/lib/llvm-20/bin:$PATH
variant=$1 wine=$(realpath "$2") probes=$(realpath "$3") mode=${4:-}
case "$variant" in
    arm64ec) host=aarch64 elf=EM_AARCH64 ;;
    wow64) host=x86_64 elf=EM_X86_64 ;;
    *) echo "Unknown Wine variant: $variant" >&2; exit 2 ;;
esac
lib=$wine/lib/wine
unix=$lib/$host-unix
native=$lib/$host-windows
inf=$wine/share/wine/wine.inf
inspect() {
    local expected=$1 file=$2 info
    shift 2
    info=$(llvm-readobj "$@" "$file") || return
    if ! grep -Eq "$expected" <<< "$info"; then
        printf 'Unexpected binary architecture or metadata in %s (expected %s)\n' "$file" "$expected" >&2
        return 1
    fi
}
check_i386() {
    inspect 'Machine: IMAGE_FILE_MACHINE_I386 ' "$1" --file-headers
    inspect 'Magic: 0x10B$' "$1" --file-headers
}
for file in ntdll.dll kernel32.dll rundll32.exe cmd.exe d3d9.dll; do
    check_i386 "$lib/i386-windows/$file"
done
check_i386 "$probes/i386.exe"
inspect 'Machine: IMAGE_FILE_MACHINE_AMD64 ' "$probes/x64.exe" --file-headers
for file in "$wine/bin/wine" "$wine/bin/wineserver" "$unix/ntdll.so" "$unix/winex11.so"; do
    inspect "Machine: $elf " "$file" --file-headers
done
if [ "$variant" = arm64ec ]; then
    inspect "Machine: $elf " "$unix/winepulse.so" --file-headers
    check_i386 "$lib/i386-windows/winepulse.drv"
fi
test -s "$inf"
if [ "$variant" = arm64ec ]; then
    inspect '^Format: COFF-ARM64X$' "$native/ntdll.dll" --coff-load-config
    for arch in ARM64 ARM64EC; do
        inspect "  $arch\$" "$native/ntdll.dll" --coff-load-config
    done
    inspect 'CHPEMetadata \[' "$probes/arm64ec.exe" --coff-load-config
    inspect '^Format: COFF-ARM64EC$' "$native/libarm64ecfex.dll" --file-headers
    inspect 'Machine: IMAGE_FILE_MACHINE_ARM64 ' "$native/libwow64fex.dll" --file-headers
    for translator in libarm64ecfex libwow64fex; do
        inspect 'Machine: EM_AARCH64 ' "$unix/$translator.so" --file-headers
    done
    grep -Fq 'Wow64\amd64,,2,"libarm64ecfex.dll"' "$inf"
    grep -Fq 'Wow64\x86,,,"libwow64fex.dll"' "$inf"
else
    for file in ntdll.dll wow64cpu.dll; do
        inspect 'Machine: IMAGE_FILE_MACHINE_AMD64 ' "$native/$file" --file-headers
    done
    grep -Fq 'Wow64\x86,,2,"wow64cpu.dll"' "$inf"
fi
printf '%s runtime layout OK\n' "$variant"
if [ "$mode" = --layout-only ]; then exit 0; fi
[ -z "$mode" ] || { echo "Unknown check mode: $mode" >&2; exit 2; }
: "${DISPLAY:?Run the execution tests under Xvfb}"

scratch=$(mktemp -d)
export WINEPREFIX=$scratch/prefix WINEDEBUG=${WINEDEBUG:--all}
export WINEDLLOVERRIDES='mscoree,mshtml,winemenubuilder.exe='
unset WINEARCH WINELOADER WINESERVER WINEDLLPATH
loader=$wine/bin/wine
server=$wine/bin/wineserver
cleanup() {
    timeout 10 "$server" -k >/dev/null 2>&1 || true
    timeout 10 "$server" -w >/dev/null 2>&1 || true
    rm -rf "$scratch"
}
trap cleanup EXIT
run() { timeout -k 5 120 "$loader" "$@"; }
expect() {
    local marker=$1 output
    shift
    if ! output=$(run "$@") || ! grep -Fq "$marker" <<< "$output"; then
        printf 'Wine check failed: expected %s from %s\n%s\n' "$marker" "$*" "$output" >&2
        return 1
    fi
    printf '%s\n' "$marker"
}
expect WINE_NATIVE_OK cmd.exe /c echo WINE_NATIVE_OK
for file in ntdll.dll rundll32.exe cmd.exe; do
    check_i386 "$WINEPREFIX/drive_c/windows/syswow64/$file"
done
expect I386_PE_OK "$probes/i386.exe"
expect THREAD_SUSPEND_OK "$probes/threads.exe"
expect X64_PE_OK "$probes/x64.exe"
if [ "$variant" = arm64ec ]; then
    expect ARM64EC_PE_OK "$probes/arm64ec.exe"
    # Recreate the legacy x86 registration and a prefix that needs updating.
    # Restart the server so Wine runs its normal prefix update at next launch.
    key='HKLM\Software\Microsoft\Wow64\x86'
    run reg.exe add "$key" /ve /t REG_SZ /d xtajit.dll /f
    expect xtajit.dll reg.exe query "$key" /ve
    timeout 15 "$server" -k
    timeout 15 "$server" -w
    printf '0\n' > "$WINEPREFIX/.update-timestamp"
    expect libwow64fex.dll reg.exe query "$key" /ve
    expect I386_PE_OK "$probes/i386.exe"
    printf 'ARM64EC prefix upgrade OK\n'
fi
