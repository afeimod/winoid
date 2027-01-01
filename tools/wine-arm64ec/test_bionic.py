import importlib.util
import fcntl
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parent


def module(name):
    spec = importlib.util.spec_from_file_location(name.replace('-', '_'), HERE / (name + '.py'))
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


check = module('check-bionic')
build = module('build-bionic')


def executable(interpreter='/system/bin/linker64', machine=183, needed='libc.so'):
    data = bytearray(512)
    data[:6] = b'\x7fELF\x02\x01'
    struct.pack_into('<H', data, 18, machine)
    struct.pack_into('<Q', data, 32, 64)
    struct.pack_into('<HH', data, 54, 56, 3)
    struct.pack_into('<IIQQQQQQ', data, 64, 1, 5, 0, 0, 0, 512, 512, 4096)
    path = interpreter.encode() + b'\0'
    data[256:256 + len(path)] = path
    struct.pack_into('<IIQQQQQQ', data, 120, 3, 4, 256, 256, 0, len(path), len(path), 1)
    struct.pack_into('<IIQQQQQQ', data, 176, 2, 6, 320, 320, 0, 48, 48, 8)
    struct.pack_into('<qQqQqQ', data, 320, 1, 1, 5, 400, 0, 0)
    text = b'\0' + needed.encode() + b'\0'
    data[400:400 + len(text)] = text
    return bytes(data)


class BionicBuildTest(unittest.TestCase):
    def test_native_flock_keeps_the_shells_lock_after_the_helper_exits(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            helper = root / 'flock'
            subprocess.run(['gcc', '-Wall', '-Wextra', '-Werror', HERE.parents[1] / 'app/src/main/cpp/gles/wine-flock.c', '-o', helper], check=True)
            with (root / 'lock').open('w') as owner, (root / 'lock').open('r') as contender:
                subprocess.run([helper, '-n', str(owner.fileno())], pass_fds=(owner.fileno(),), check=True)
                with self.assertRaises(BlockingIOError):
                    fcntl.flock(contender, fcntl.LOCK_EX | fcntl.LOCK_NB)
                subprocess.run([helper, '-u', str(owner.fileno())], pass_fds=(owner.fileno(),), check=True)
                fcntl.flock(contender, fcntl.LOCK_EX | fcntl.LOCK_NB)

    def test_android_loader_and_dynamic_dependencies_are_read_from_elf(self):
        self.assertEqual(('/system/bin/linker64', ['libc.so']), check.elf(executable()))

    def test_glibc_and_wrong_unix_architectures_are_rejected(self):
        for data in [executable(interpreter='/lib/ld-linux-aarch64.so.1'),
                     executable(needed='libc.so.6'), executable(machine=62)]:
            with self.assertRaises(ValueError):
                check.elf(data)
        self.assertIsNone(check.elf(b'#!/bin/sh\n'))
        with self.assertRaisesRegex(ValueError, 'prefix'):
            check.elf(executable() + b'/data/data/com.linbox/files/rootfs')

    def test_runtime_archive_cannot_depend_on_links_outside_its_tree(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'usr/lib').mkdir(parents=True)
            (root / 'usr/lib/escaping.so').symlink_to('/bin/sh')
            with self.assertRaisesRegex(ValueError, 'runtime link'):
                check.check(root)

    def test_reference_workspace_keeps_winoid_prefix_and_verified_local_source(self):
        with tempfile.TemporaryDirectory() as temporary:
            work = Path(temporary)
            archive = work / 'wine-source.tar'
            archive.write_bytes(b'verified source fixture')
            sources = {'wine': ('11.0', 'https://invalid.example/never-fetched', build.sha256(archive))}
            sources['proton10'] = ('10.0', sources['wine'][1], sources['wine'][2])
            with patch.object(build, 'SOURCES', sources):
                recipe, version = build.configure(work, 'wine')
                self.assertEqual('11.0', version)
                custom = (recipe / 'custom.conf').read_text()
                self.assertIn(build.PREFIX, custom)
                wine = (recipe / 'projects/hangover-wine/build.sh').read_text()
                self.assertIn('urlType="others"', wine)
                self.assertIn('\ncustom_url() {\n', wine)
                self.assertIn('--enable-archs=arm64ec,aarch64,i386', wine)
                for path in [recipe / 'custom.conf', recipe / 'projects/hangover-wine/build.sh']:
                    subprocess.run(['bash', '-n', path], check=True)
                proton, _ = build.configure(work, 'proton10')
                self.assertEqual((HERE / 'proton10-arm64-wdscore.patch').read_bytes(),
                                 (proton / 'projects/hangover-wine/0023-wdscore-i386.patch.beforehostbuild').read_bytes())
                archive.write_bytes(b'corrupt')
                with self.assertRaisesRegex(ValueError, 'checksum'):
                    build.configure(work, 'wine')


if __name__ == '__main__':
    unittest.main()
