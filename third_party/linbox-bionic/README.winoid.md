# LinBox Bionic build reference

Snapshot of the user-provided linbox-main/rootfs, licensed under GPL-3.0
(see LICENSE). UPSTREAM.json records the SHA-256 of each original file.
Winoid expands rootfsBase/appPrefix in the Wine patch loop, loads custom.conf
in the rootfs exporter, and creates the libglapi SONAME alias only when the
library exists. Build through tools/wine-arm64ec/build-runtime.sh or
build-component.py; do not build in this directory.
The Debian/Ubuntu host installer pins Meson to 1.12.1 to avoid the empty
cross-build RPATH emitted by 1.13.1 (FreeType fails with stray --end-group).
License files are copied with symlinks dereferenced so source-only LICENSES/
directories are not required in the exported runtime.

The Wine recipe remains projects/hangover-wine/build.sh: Android NDK r29,
API 28, LLVM-mingw, native aarch64 Unix modules and arm64ec/aarch64/i386 PE,
with the reference dependency graph and Android compatibility patches.
