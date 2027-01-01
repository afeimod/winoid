#!/bin/bash
# Use the same x64 -> FEX -> ARM64EC path as the file manager.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
obj=${1:-obj-arm64ec-i386}
source=wine-11.0
if [ "$#" -gt 1 ]; then source=$2; fi
mkdir -p wgl-libs
imports() {
    local dll=$1
    shift
    printf 'LIBRARY %s.dll\nEXPORTS\n' "$dll" >"wgl-libs/$dll.def"
    printf ' %s\n' "$@" >>"wgl-libs/$dll.def"
    llvm-dlltool -m i386:x86-64 -d "wgl-libs/$dll.def" -l "wgl-libs/$dll.lib"
}
imports kernel32 GetStdHandle WriteFile ExitProcess
imports user32 CreateWindowExA GetDC ReleaseDC DestroyWindow
imports gdi32 ChoosePixelFormat SetPixelFormat
imports opengl32 wglCreateContext wglMakeCurrent wglDeleteContext glClearColor glClear glGetString glReadPixels glGetError
clang -target x86_64-windows -O1 -fno-stack-protector -nostdlib -fuse-ld=lld \
    -Wl,/subsystem:console,/entry:mainCRTStartup -I"$obj/include" -I"$source/include" -I"$source/include/msvcrt" \
    "$here/wgl.c" wgl-libs/{kernel32,user32,gdi32,opengl32}.lib -o wgl.exe
imports d3d9 Direct3DCreate9
clang -target x86_64-windows -O1 -fno-stack-protector -nostdlib -fuse-ld=lld \
    -Wl,/subsystem:console,/entry:mainCRTStartup -I"$obj/include" -I"$source/include" -I"$source/include/msvcrt" \
    "$here/d3d9.c" wgl-libs/{kernel32,user32,d3d9}.lib -o d3d9-test.exe

imports32() {
    local dll=$1
    shift
    printf 'LIBRARY %s.dll\nEXPORTS\n' "$dll" >"wgl-libs/$dll-32.def"
    printf ' %s\n' "$@" >>"wgl-libs/$dll-32.def"
    llvm-dlltool -m i386 -k -d "wgl-libs/$dll-32.def" -l "wgl-libs/$dll-32.lib"
}
imports32 kernel32 GetStdHandle@4 WriteFile@20 ExitProcess@4
imports32 user32 CreateWindowExA@48 DestroyWindow@4
imports32 winmm waveOutGetNumDevs@0 waveOutOpen@24 waveOutPrepareHeader@12 waveOutWrite@12 waveOutUnprepareHeader@12 waveOutClose@4
imports32 kernel32 GetStdHandle@4 WriteFile@20 ExitProcess@4 Sleep@4
clang -target i686-windows -fno-builtin -O1 -fno-stack-protector -nostdlib -fuse-ld=lld \
    -Wl,/subsystem:console,/entry:mainCRTStartup -I"$obj/include" -I"$source/include" -I"$source/include/msvcrt" \
    "$here/audio.c" wgl-libs/{kernel32,winmm}-32.lib -o audio-test.exe
imports32 vulkan-1 vkCreateInstance@12 vkEnumeratePhysicalDevices@12 vkCreateWin32SurfaceKHR@16 \
    vkGetPhysicalDeviceProperties@8 vkGetPhysicalDeviceQueueFamilyProperties@12 vkGetPhysicalDeviceSurfaceSupportKHR@20 \
    vkGetPhysicalDeviceSurfaceFormatsKHR@20 vkDestroySurfaceKHR@16 vkDestroyInstance@8
clang -target i686-windows -fno-builtin -O1 -fno-stack-protector -nostdlib -fuse-ld=lld \
    -Wl,/subsystem:console,/entry:mainCRTStartup -I"$obj/include" -I"$source/include" -I"$source/include/msvcrt" \
    "$here/vulkan.c" wgl-libs/{kernel32,user32,vulkan-1}-32.lib -o vulkan-test.exe
