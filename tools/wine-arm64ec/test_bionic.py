import importlib.util
import base64
import fcntl
import json
import os
from pathlib import Path
import shutil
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
package = module('package-bionic')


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


def install_licenses(work, custom=''):
    # Exercise the actual packaging function without starting a cross-build.
    script = (build.REFERENCE / 'build-rootfs-arch.sh').read_text()
    start = script.index('install_license() {')
    function = script[start:script.index('\n# @package', start)]
    environment = dict(os.environ, wsDir=str(work), srcDir=str(work / 'src'),
                       pjName='glib', destDir=str(work / 'runtime'), prefix='/usr',
                       pkgSrcDir='', agreementTargetFile=str(custom))
    subprocess.run(['bash', '-e', '-c', 'info() { :; }; warn() { :; };\n' +
                    function + '\ninstall_license'], env=environment, check=True)


def translated_pe(pe32=False, languages=(0x0409, 0x0804), resource_type=6):
    """A PE resource tree whose file offsets differ from its virtual addresses."""
    data = bytearray(1024)
    data[:2] = b'MZ'
    struct.pack_into('<I', data, 0x3c, 0x80)
    data[0x80:0x84] = b'PE\0\0'
    opt_size = 224 if pe32 else 240
    struct.pack_into('<HH', data, 0x84, 0x14c if pe32 else 0xaa64, 1)
    struct.pack_into('<H', data, 0x94, opt_size)
    struct.pack_into('<H', data, 0x98, 0x10b if pe32 else 0x20b)
    directories = 0x98 + (96 if pe32 else 112)
    struct.pack_into('<II', data, directories + 16, 0x3000, 512)
    section = 0x98 + opt_size
    struct.pack_into('<IIII', data, section + 8, 512, 0x3000, 512, 512)
    for offset, count in [(0, 1), (24, 1), (48, len(languages))]:
        struct.pack_into('<HH', data, 512 + offset + 12, 0, count)
    struct.pack_into('<II', data, 528, resource_type, 0x80000018)
    struct.pack_into('<II', data, 552, 1, 0x80000030)
    for index, language in enumerate(languages):
        leaf = 64 + len(languages) * 8 + index * 16
        struct.pack_into('<II', data, 576 + index * 8, language, leaf)
        struct.pack_into('<IIII', data, 512 + leaf, 0x3100, 4, 0, 0)
    data[768:772] = b'UI!!'
    return bytes(data)


class BionicBuildTest(unittest.TestCase):
    def test_both_packages_keep_wine_icon_and_both_display_choices(self):
        for flavor in ('wine', 'proton10'):
            with self.subTest(flavor=flavor), tempfile.TemporaryDirectory() as temporary:
                stage = Path(temporary)
                app = stage / 'linux'
                app.mkdir()
                (app / 'start.sh').write_text('#!/system/bin/sh\nexit 0\n')
                manifest = package.stage_manifest(stage, flavor)
                subprocess.run(['node', build.ROOT / 'tools/pack-ape.mjs', stage], check=True, capture_output=True)
                with (stage / (manifest['id'] + '.ape')).open('rb') as archive:
                    self.assertEqual(b'APE2', archive.read(4))
                    length, = struct.unpack('<I', archive.read(4))
                    header = json.loads(archive.read(length))
                launcher = header['launcher']
                self.assertEqual('bionic', launcher['libc'])
                self.assertEqual('x11-or-native', launcher['presentation'])
                self.assertEqual('scale', launcher['resize'])
                self.assertEqual('start.sh', launcher['entry'])
                self.assertEqual('direct', launcher['gpuTransport'])
                self.assertEqual((build.ROOT / 'termux-x11/src/main/res/drawable-hdpi/icon_wine.png').read_bytes(),
                                 base64.b64decode(header['icon'].split(',', 1)[1]))

    def test_embedded_ui_languages_in_pe32_and_pe32plus(self):
        for pe32 in (False, True):
            for kind in (4, 5, 6):
                with self.subTest(pe32=pe32, resource_type=kind):
                    self.assertEqual({0x0409, 0x0804}, check.pe_ui_languages(
                        translated_pe(pe32=pe32, resource_type=kind)))
        # A translated version-info record alone does not prove UI translation.
        self.assertEqual(set(), check.pe_ui_languages(translated_pe(resource_type=16)))

    def test_embedded_wine_translations_do_not_require_installed_mo_catalogs(self):
        with tempfile.TemporaryDirectory() as temporary:
            wine = Path(temporary)
            for arch in ('aarch64', 'i386'):
                for name in ('shell32.dll', 'winecfg.exe'):
                    path = wine / f'lib/wine/{arch}-windows' / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(translated_pe(pe32=arch == 'i386'))
            check.check_wine_translations(wine)
            self.assertFalse((wine / 'share/locale').exists())
            path.write_bytes(translated_pe(pe32=True, languages=(0x0409,)))
            with self.assertRaisesRegex(ValueError, 'winecfg.exe.*zh_CN'):
                check.check_wine_translations(wine)
            path.unlink()
            with self.assertRaisesRegex(ValueError, 'winecfg.exe'):
                check.check_wine_translations(wine)

    def test_invalid_pe_resource_directories_and_payloads_are_rejected(self):
        for field, value in [(528 + 4, 0xffffffff), (576 + 4, 0x80000000),
                             (592, 0x9000), (592 + 4, 0x10000)]:
            data = bytearray(translated_pe())
            struct.pack_into('<I', data, field, value)
            with self.subTest(field=field, value=value):
                with self.assertRaises(ValueError):
                    check.pe_ui_languages(bytes(data))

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

    def test_wine_runtime_without_the_virgl_client_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            gallium = root / 'usr/lib/libgallium.so'
            gallium.parent.mkdir(parents=True)
            gallium.write_bytes(executable())
            with self.assertRaisesRegex(ValueError, 'Missing Bionic Mesa virpipe driver'):
                check.check(root)
            gallium.write_bytes(executable() + b'virpipe\0')
            with self.assertRaisesRegex(ValueError, 'Missing Wine GPU dependency'):
                check.check(root)

    def test_source_and_custom_license_links_survive_runtime_packaging(self):
        with tempfile.TemporaryDirectory(prefix='bionic-licenses-') as temporary:
            work = Path(temporary)
            source = work / 'src/glib'
            texts = source / 'LICENSES'
            texts.mkdir(parents=True)
            (texts / 'LGPL-2.1.txt').write_text('GLib license text\n')
            (source / 'COPYING').symlink_to('LICENSES/LGPL-2.1.txt')
            (source / 'COPYING.custom').symlink_to(texts / 'LGPL-2.1.txt')
            custom = work / 'custom'
            custom.mkdir()
            (custom / 'NOTICE').symlink_to('../src/glib/LICENSES/LGPL-2.1.txt')
            install_licenses(work, custom / 'NOTICE')
            runtime = work / 'runtime'
            for name in ['COPYING', 'COPYING.custom', 'NOTICE']:
                license_file = runtime / 'usr/share/licenses/glib' / name
                self.assertFalse(license_file.is_symlink())
                self.assertEqual('GLib license text\n', license_file.read_text())
            self.assertTrue((source / 'COPYING').is_symlink())
            # The runtime must remain valid after both source trees disappear.
            (runtime / 'usr/local/bin').mkdir(parents=True)
            (runtime / 'usr/local/bin/box64').write_bytes(executable())
            (runtime / 'usr/bin').mkdir()
            (runtime / 'usr/bin/box64').symlink_to('../local/bin/box64')
            archive = work / 'runtime.tar'
            subprocess.run(['tar', '-cf', archive, '-C', runtime, 'usr'], check=True)
            shutil.rmtree(work / 'src')
            shutil.rmtree(custom)
            extracted = work / 'extracted'
            extracted.mkdir()
            subprocess.run(['tar', '-xf', archive, '-C', extracted], check=True)
            check.check(extracted, component='box64')

    def test_license_rebuild_replaces_old_links_without_overwriting_their_targets(self):
        with tempfile.TemporaryDirectory() as temporary:
            work = Path(temporary)
            source = work / 'src/glib'
            source.mkdir(parents=True)
            (source / 'COPYING').write_text('current license\n')
            custom = work / 'NOTICE'
            custom.write_text('current notice\n')
            old = work / 'old-license'
            old.write_text('previous source license\n')
            dest = work / 'runtime/usr/share/licenses/glib'
            dest.mkdir(parents=True)
            (dest / 'COPYING').symlink_to(old)
            (dest / 'NOTICE').symlink_to('missing-source-license')
            for _ in range(2):
                install_licenses(work, custom)
                self.assertFalse((dest / 'COPYING').is_symlink())
                self.assertFalse((dest / 'NOTICE').is_symlink())
                self.assertEqual('current license\n', (dest / 'COPYING').read_text())
                self.assertEqual('current notice\n', (dest / 'NOTICE').read_text())
                self.assertEqual('previous source license\n', old.read_text())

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
                self.assertIn('-Dgallium-drivers=softpipe,freedreno,zink,virgl ',
                              (recipe / 'projects/mesa/build.sh').read_text())
                wine = (recipe / 'projects/hangover-wine/build.sh').read_text()
                self.assertIn('urlType="others"', wine)
                self.assertIn('\ncustom_url() {\n', wine)
                self.assertIn('--enable-archs=arm64ec,aarch64,i386', wine)
                suspend = 'projects/hangover-wine/0023-wine11-suspend.patch.beforehostbuild'
                self.assertEqual((HERE / 'wine11-thread-suspend.patch').read_bytes(),
                                 (recipe / suspend).read_bytes())
                for path in [recipe / 'custom.conf', recipe / 'projects/hangover-wine/build.sh']:
                    subprocess.run(['bash', '-n', path], check=True)
                proton_work = work / 'proton10'
                proton_work.mkdir()
                (proton_work / 'wine-source.tar').write_bytes(archive.read_bytes())
                proton, _ = build.configure(proton_work, 'proton10')
                self.assertFalse((proton / suspend).exists())
                self.assertEqual((HERE / 'proton10-arm64-wdscore.patch').read_bytes(),
                                 (proton / 'projects/hangover-wine/0023-wdscore-i386.patch.beforehostbuild').read_bytes())
                archive.write_bytes(b'corrupt')
                with self.assertRaisesRegex(ValueError, 'checksum'):
                    build.configure(work, 'wine')


if __name__ == '__main__':
    unittest.main()
