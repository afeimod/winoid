import importlib.util
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('wine_global_pack', HERE / 'pack.py')
pack = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pack)


class WineGlobalTest(unittest.TestCase):
    def test_vulkan_icd_is_independent_of_renderer_and_gl_transport(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            shutil.copyfile(HERE.parent / 'wine-arm64ec/start.sh', root / 'start.sh')
            shutil.copyfile(HERE / 'vulkan.sh', root / 'vulkan.sh')
            launch = root / 'launch.sh'
            launch.write_text('#!/bin/sh\nprintenv VK_DRIVER_FILES || true\nprintenv WINOID_WINE_GL\n')
            launch.chmod(0o700)
            environment = dict(os.environ, HOME=temporary, WINOID_FRAME_DIR=temporary, WINOID_GRAPHICS_DIR=str(root / 'graphics'))
            for mode in ['android', 'zink', 'gles-system', 'zink-system', 'zink-custom', 'software']:
                for transport in ['direct', 'virpipe']:
                    result = subprocess.run(['sh', root / 'start.sh'], env=dict(environment,
                        WINOID_LINUX_RENDERER=mode, WINOID_LINUX_GPU_TRANSPORT=transport,
                        WINOID_WINE_VULKAN_ICD='/app/custom/icd.json'), capture_output=True, text=True, check=True)
                    self.assertIn('/app/custom/icd.json\n', result.stdout)
                    self.assertIn('WINE_GL_TRANSPORT=' + ('software' if mode == 'software' else 'virgl' if transport == 'virpipe' else 'direct'), result.stdout)
            for mode in ['gles-system', 'zink-system', 'zink-custom']:
                result = subprocess.run(['sh', root / 'start.sh'], env=dict(environment,
                    WINOID_LINUX_RENDERER=mode, WINOID_LINUX_GPU_TRANSPORT='direct'),
                    capture_output=True, text=True, check=True)
                self.assertIn('missing-' + ('custom' if mode == 'zink-custom' else 'system') + '-icd.json', result.stdout)
                self.assertNotIn('freedreno_icd', result.stdout)

    def test_drive_links_are_idempotent_and_prefix_cleanup_preserves_external_data(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            prefix = root / 'prefix'
            downloads, exagear = root / 'Download', root / 'exagear'
            for folder in [downloads, exagear]:
                folder.mkdir(); (folder / 'keep.txt').write_text('external user data')
            env = dict(os.environ, WINEPREFIX=str(prefix), WINOID_WINE_DOWNLOAD=str(downloads), WINOID_WINE_EXAGEAR=str(exagear))
            for _ in range(2):
                subprocess.run(['sh', HERE / 'drives.sh'], env=env, check=True, capture_output=True)
            self.assertTrue((prefix / 'dosdevices/d:').is_symlink())
            self.assertEqual((prefix / 'dosdevices/e:').resolve(), exagear)
            shutil.rmtree(prefix)
            for folder in [downloads, exagear]:
                self.assertEqual((folder / 'keep.txt').read_text(), 'external user data')
            (prefix / 'dosdevices/d:').mkdir(parents=True)
            (prefix / 'dosdevices/d:/keep.txt').write_text('existing prefix data')
            result = subprocess.run(['sh', HERE / 'drives.sh'], env=env, capture_output=True)
            self.assertEqual(result.returncode, 73)
            self.assertEqual((prefix / 'dosdevices/d:/keep.txt').read_text(), 'existing prefix data')

    def test_selected_resolution_reaches_both_wine_presentations(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            shutil.copyfile(HERE.parent / 'wine-arm64ec/start.sh', root / 'start.sh')
            shutil.copyfile(HERE / 'vulkan.sh', root / 'vulkan.sh')
            (root / 'arm64').mkdir()
            (root / 'frames').touch()
            for path in (root / 'launch.sh', root / 'arm64/display'):
                path.write_text('#!/bin/sh\nprintf "DESKTOP=%s\\n" "$WINE_DESKTOP"\nprintf "ARG=%s\\n" "$@"\n')
                path.chmod(0o700)
            environment = dict(os.environ, HOME=temporary, WINOID_LINUX_RENDERER='software',
                               WINOID_FRAME_DIR=temporary, WINOID_WINE_DESKTOP='1343x813')
            for mode, arguments in [('x11', ['custom argument']), ('native', ['custom argument', '1343', '813'])]:
                result = subprocess.run(['sh', root / 'start.sh', *arguments],
                                        env=dict(environment, WINOID_LINUX_PRESENTATION=mode),
                                        capture_output=True, text=True, check=True)
                self.assertIn('DESKTOP=1343x813\n', result.stdout)
                self.assertIn('ARG=custom argument\n', result.stdout)
                if mode == 'native':
                    self.assertIn('ARG=1343\nARG=813\nARG=--fixed-size\n', result.stdout)


    def test_cold_and_partial_prefixes_boot_once_and_keep_external_drives(self):
        for partial in (False, True):
            with self.subTest(partial=partial), tempfile.TemporaryDirectory(prefix='wine prefix ') as temporary:
                root = Path(temporary)
                prefix = root / 'prefix'
                if partial:
                    (prefix / 'dosdevices').mkdir(parents=True)
                    (prefix / 'system.reg').touch()
                shutil.copyfile(HERE / 'drives.sh', root / 'drives.sh')
                for name in ('Download', 'exagear'):
                    (root / name).mkdir()
                    (root / name / 'keep.txt').write_text('external data')
                loader = root / 'wine'
                loader.write_text(r"""#!/bin/sh
set -eu
printf '%s\n' "$*" >> "$WINEPREFIX/calls"
if [ "$1" = wineboot.exe ]; then
    if [ ! -d "$WINEPREFIX/dosdevices" ]; then
        mkdir -p "$WINEPREFIX/dosdevices" "$WINEPREFIX/drive_c"
        ln -s ../drive_c "$WINEPREFIX/dosdevices/c:"
        ln -s / "$WINEPREFIX/dosdevices/z:"
    fi
    mkdir -p "$WINEPREFIX/dosdevices/c:/windows"
    # system.reg intentionally stays buffered until after this test launch.
fi
if [ "$1" = cmd.exe ]; then test -d "$WINEPREFIX/dosdevices/c:/windows"; fi
if [ "$1" = application.exe ]; then
    test -L "$WINEPREFIX/dosdevices/d:"
    test -L "$WINEPREFIX/dosdevices/e:"
    printf 'APPLICATION_READY\n'
fi
""")
                loader.chmod(0o700)
                settings = dict(WINOID_WINE_LOCALE='C.UTF-8', WINOID_WINE_GRAPHICS='dxvk',
                    WINOID_WINE_D3D_VERSION='test', WINOID_WINE_VKD3D='builtin',
                    WINOID_WINE_TRANSLATOR='builtin', WINOID_WINE_CPU='cpu.dll', WINOID_WINE_FONTS='0',
                    WINOID_WINE_OVERRIDES='', WINOID_WINE_REVISION='test')
                config = root / 'settings.conf'
                config.write_text(''.join(f'export {key}={shlex.quote(value)}\n' for key, value in settings.items()))
                environment = dict(os.environ, WINEPREFIX=str(prefix), WINOID_WINE_GLOBAL=str(root),
                    WINOID_WINE_CONFIG=str(config), WINOID_FRAME_DIR=str(root),
                    WINOID_WINE_DOWNLOAD=str(root / 'Download'), WINOID_WINE_EXAGEAR=str(root / 'exagear'))
                for _ in range(2):
                    result = subprocess.run(['sh', HERE / 'loader.sh', loader, 'application.exe'],
                        env=environment, capture_output=True, text=True, timeout=10)
                    self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                    self.assertIn('APPLICATION_READY', result.stdout)
                self.assertEqual(1, (prefix / 'calls').read_text().count('wineboot.exe -i'))
                self.assertEqual('test\n', (prefix / '.winoid-global/applied').read_text())
                self.assertEqual(root / 'Download', (prefix / 'dosdevices/d:').resolve())
                self.assertEqual(root / 'exagear', (prefix / 'dosdevices/e:').resolve())
                shutil.rmtree(prefix)
                for name in ('Download', 'exagear'):
                    self.assertEqual('external data', (root / name / 'keep.txt').read_text())

    def test_unsuccessful_boot_cannot_commit_a_ready_prefix(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            loader = root / 'wine'
            loader.write_text('#!/bin/sh\nexit 0\n')
            loader.chmod(0o700)
            settings = dict(WINOID_WINE_LOCALE='C.UTF-8', WINOID_WINE_CPU='cpu.dll',
                WINOID_WINE_OVERRIDES='', WINOID_WINE_FONTS='0', WINOID_WINE_REVISION='broken')
            config = root / 'settings.conf'
            config.write_text(''.join(f'export {key}={shlex.quote(value)}\n' for key, value in settings.items()))
            environment = dict(os.environ, WINEPREFIX=str(root / 'prefix'), WINOID_WINE_GLOBAL=str(root),
                WINOID_WINE_CONFIG=str(config), WINOID_FRAME_DIR=str(root))
            result = subprocess.run(['sh', HERE / 'loader.sh', loader, 'application.exe'],
                env=environment, capture_output=True, text=True)
            self.assertEqual(70, result.returncode, result.stderr)
            self.assertFalse((root / 'prefix/.winoid-global/applied').exists())
            self.assertEqual('failed\n', (root / 'wine-stage').read_text())

    def test_reference_choices_and_archives(self):
        defaults, choices = pack.configuration()
        self.assertEqual(defaults['BOX64_DYNAREC_BIGBLOCK'], '3')
        self.assertEqual(defaults['WINEESYNC'], '0')
        self.assertEqual(defaults['WINEFSYNC'], '0')
        self.assertEqual(choices['BOX64_DYNAREC_BIGBLOCK'], ['0', '1', '2', '3'])
        self.assertNotIn('WINEDLLOVERRIDES', defaults)
        self.assertNotIn('GALLIUM_DRIVER', defaults)
        self.assertFalse(any('/data/data/' in value for value in defaults.values()))
        for kind in pack.KINDS:
            for archive in (pack.ROOT / 'opt' / kind).iterdir():
                if archive.suffix not in ('.tgz', '.tzst'):
                    continue
                files = list(pack.archive_files(archive))
                self.assertTrue(files, archive)
                for relative, data in files:
                    self.assertIn(relative.split('/')[0], ('system32', 'syswow64'))
                    self.assertEqual(data[:2], b'MZ', archive)

    def test_switch_restores_dlls_and_applies_before_every_invocation(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            prefix = root / 'prefix'
            shutil.copyfile(HERE / 'drives.sh', root / 'drives.sh')
            windows = prefix / 'drive_c/windows'
            (windows / 'system32').mkdir(parents=True)
            (prefix / 'dosdevices').mkdir()
            (prefix / 'dosdevices/c:').symlink_to('../drive_c')
            (prefix / 'system.reg').touch()
            (windows / 'system32/d3d9.dll').write_text('wine-original')
            # Upgrade an existing audio-disabled prefix using the installed layout.
            loader = root / 'runtime/bin/wine'
            loader.parent.mkdir(parents=True)
            for arch in ['aarch64', 'i386']:
                native = root / f'runtime/lib/wine/{arch}-windows'
                native.mkdir(parents=True)
                (native / 'winepulse.drv').write_text(arch + '-pulse')
            for kind, version, members in (
                    ('dxvk', 'test', ['d3d9.dll', 'dxgi.dll']),
                    ('wined3d', 'test', ['d3d9.dll', 'wined3d.dll']),
                    ('vkd3d', 'test', ['d3d12.dll']),
                    ('wowbox64', 'test', ['wowbox64.dll'])):
                folder = root / f'components/{kind}/{version}/system32'
                folder.mkdir(parents=True)
                for member in members:
                    (folder / member).write_text(kind)
            (root / 'fonts').mkdir()
            (root / 'fonts/TerminalCJK.ttf').write_text('font')
            loader.write_text('#!/bin/sh\nprintf "%s|%s|%s|%s\\n" "$LANG" "$HODLL" "$BOX64_DYNAREC_BIGBLOCK" "$*" >> "$WINEPREFIX/calls"\n')
            loader.chmod(0o700)
            configuration = root / 'settings.conf'
            settings = dict(WINOID_WINE_LOCALE='C.UTF-8', WINOID_WINE_GRAPHICS='dxvk',
                            WINOID_WINE_D3D_VERSION='test', WINOID_WINE_VKD3D='test',
                            WINOID_WINE_TRANSLATOR='builtin', WINOID_WINE_TRANSLATOR_VERSION='builtin',
                            WINOID_WINE_CPU='libwow64fex.dll', WINOID_WINE_FONTS='1', WINOID_WINE_FEX_VERSION='test',
                            WINOID_WINE_FONT_FAMILY='Sarasa Mono SC', WINOID_WINE_OVERRIDES='d3d9=n,b',
                            BOX64_DYNAREC_BIGBLOCK='3', WINOID_WINE_REVISION='one')

            def run(shell='sh'):
                configuration.write_text(''.join(f'export {key}={shlex.quote(value)}\n' for key, value in settings.items()))
                environment = dict(os.environ, WINEPREFIX=str(prefix), WINOID_WINE_GLOBAL=str(root),
                                   WINOID_FRAME_DIR=str(root),
                                   WINOID_WINE_CONFIG=str(configuration))
                return subprocess.run([shell, HERE / 'loader.sh', loader, 'application.exe'],
                                      env=environment, capture_output=True, text=True, check=True)

            first = run('/system/bin/sh' if os.access('/system/bin/sh', os.X_OK) else shutil.which('mksh') or 'sh')
            self.assertIn('WINOID_WINE_STAGE=components', first.stderr)
            self.assertIn('WINOID_WINE_STAGE=ready', first.stderr)
            self.assertEqual((root / 'wine-stage').read_text().strip(), 'ready')
            self.assertEqual((windows / 'system32/d3d9.dll').read_text(), 'dxvk')
            self.assertEqual((windows / 'system32/winepulse.drv').read_text(), 'aarch64-pulse')
            self.assertEqual((windows / 'syswow64/winepulse.drv').read_text(), 'i386-pulse')
            self.assertEqual((windows / 'system32/d3d12.dll').read_text(), 'vkd3d')
            calls = (prefix / 'calls').read_text()
            self.assertIn('C.UTF-8|libwow64fex.dll|3|reg.exe', calls)
            run()
            self.assertEqual((prefix / 'calls').read_text().count('reg.exe'), calls.count('reg.exe'))
            loader.write_text(loader.read_text() + 'test "$(printenv WINOID_TEST_FAIL || true)" != 1\n')
            settings.update(WINOID_WINE_GRAPHICS='wined3d', WINOID_WINE_REVISION='failed', WINOID_TEST_FAIL='1')
            with self.assertRaises(subprocess.CalledProcessError):
                run()
            self.assertFalse((prefix / '.winoid-global/applied').exists())
            settings.pop('WINOID_TEST_FAIL')
            settings.update(WINOID_WINE_GRAPHICS='dxvk', WINOID_WINE_REVISION='one')
            run()
            self.assertEqual((windows / 'system32/d3d9.dll').read_text(), 'dxvk')
            settings.update(WINOID_WINE_GRAPHICS='wined3d', WINOID_WINE_TRANSLATOR='wowbox64',
                            WINOID_WINE_TRANSLATOR_VERSION='test', WINOID_WINE_CPU='wowbox64.dll',
                            WINOID_WINE_REVISION='two')
            run()
            self.assertEqual((windows / 'system32/d3d9.dll').read_text(), 'wined3d')
            self.assertFalse((windows / 'system32/dxgi.dll').exists())
            self.assertTrue((windows / 'system32/wowbox64.dll').exists())
            settings.update(WINOID_WINE_D3D_VERSION='builtin', WINOID_WINE_VKD3D='builtin',
                            WINOID_WINE_TRANSLATOR='builtin', WINOID_WINE_CPU='libwow64fex.dll',
                            WINOID_WINE_FONTS='0', WINOID_WINE_REVISION='three')
            run()
            self.assertEqual((windows / 'system32/d3d9.dll').read_text(), 'wine-original')
            for member in ('dxgi.dll', 'wined3d.dll', 'wowbox64.dll', 'd3d12.dll'):
                self.assertFalse((windows / f'system32/{member}').exists(), member)
            self.assertFalse((windows / 'Fonts/TerminalCJK.ttf').exists())


if __name__ == '__main__':
    unittest.main()
