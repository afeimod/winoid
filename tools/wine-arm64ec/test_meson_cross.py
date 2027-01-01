"""Exercise Meson's cross-build RPATH handling without downloading the NDK.

The host compiler produces a disposable external shared library. Marking the
Meson target as Android with needs_exe_wrapper reproduces the RPATH generation
used for FreeType's Bionic dependencies; this does not validate the Android ABI.
"""
import os
from pathlib import Path
import shlex
import subprocess
import sys
import tempfile
import unittest


class MesonCrossTest(unittest.TestCase):
    def test_external_shared_library_does_not_emit_an_empty_rpath(self):
        compiler = shlex.split(os.environ.get('CC', 'cc'))
        meson = [sys.executable, '-m', 'mesonbuild.mesonmain']
        with tempfile.TemporaryDirectory(prefix='winoid-meson-') as temporary:
            root = Path(temporary)
            source = root / 'source'
            source.mkdir()
            libdir = root / 'prefix/lib'
            libdir.mkdir(parents=True)
            (root / 'dependency.c').write_text('int dependency(void) { return 42; }\n')
            (source / 'consumer.c').write_text(
                'int dependency(void); int consumer(void) { return dependency(); }\n')
            subprocess.run(compiler + ['-shared', '-fPIC', str(root / 'dependency.c'),
                                      '-Wl,-soname,libdependency.so', '-o', str(libdir / 'libdependency.so')],
                           check=True)
            (root / 'cross.ini').write_text(f'''[binaries]
c = {compiler!r}
[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
[properties]
needs_exe_wrapper = true
''')
            (source / 'meson.build').write_text(f'''project('cross-rpath-regression', 'c')
cc = meson.get_compiler('c')
dep = cc.find_library('dependency', dirs: '{libdir}')
shared_library('consumer', 'consumer.c', dependencies: dep, install: true)
''')
            subprocess.run(meson + ['setup', str(root / 'build'), str(source),
                                    '--cross-file', str(root / 'cross.ini')], check=True)
            # Both generation and linking matter: an empty -Wl,-rpath, makes
            # Clang drop its empty argument, swallowing the next linker option.
            subprocess.run(meson + ['compile', '-C', str(root / 'build')], check=True)
            ninja = (root / 'build/build.ninja').read_text()
            self.assertNotIn('-Wl,-rpath, ', ninja)
            self.assertTrue((root / 'build/libconsumer.so').is_file())
            subprocess.run(meson + ['install', '-C', str(root / 'build'),
                                    '--destdir', str(root / 'installed')], check=True)
            self.assertTrue(any((root / 'installed').rglob('libconsumer.so')))


if __name__ == '__main__':
    unittest.main()
