revision="1.2.5"
url="https://xorg.freedesktop.org/archive/individual/lib/libXtst-${revision}.tar.xz"
urlType="tar"
arch="aarch64"
buildSys="autotools"
license="MIT"
deps="libX11 libXext libXi xorgproto"
args="--disable-specs"

install() {
  make install DESTDIR="${destDir}" || return 1
  cd "${destDir}/${prefix}/lib" || return 1
  ln -sf libXtst.so libXtst.so.6
}
