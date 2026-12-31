# Bionic dependencies for user-installed Vulkan wrapper ICDs

These packages are pinned from the official Termux main repository. sources.json
records each download URL, package version and SHA-256. The build is offline:
tools/minecraft/build_wrapper_support.py verifies the local DEBs before extracting
only the libraries needed by the four user-provided wrapper archives.
Build prerequisites are Python 3, dpkg-deb and patchelf; the manual Android
workflow installs patchelf explicitly.

The APK contains a versioned gpu-wrapper/libraries.zip and its hash manifest.
It includes XCB, Xau, Xdmcp, X11-xcb, DRM, xshmfence, Android shared memory,
Android support, libc++, zlib and zstd. Package license files and their referenced
common license texts (termux-licenses) are copied into gpu-wrapper/notices.
No terminal, package manager, X server or rootfs installation is required.

Older wrappers depend on libandroid-sysvshm.so. A second copy of the pinned real
libandroid-shmem implementation is given this SONAME with patchelf, retaining
16 KiB load alignment. It supplies the actual libandroid_shmget/shmat/shmctl/shmdt
implementation; it does not substitute success stubs. Bionic load tests cover
resolution of these references. Cross-process X11 shared-memory behavior and
Wine WSI are outside those tests.

Imported wrapper archives can contain old libadrenotools and hook binaries.
Production uses Winoid's separately built, patched copies first. The user-supplied
wrapper implementations remain user imports and are not bundled into the APK.
