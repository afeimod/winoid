#!/usr/bin/env python3
"""Check canonical launcher arguments, environment boundaries and process cleanup.

Uses a recording PRoot substitute; full Android PRoot execution is a separate
device check, and is never reported as covered by these tests.
"""
import json
import os
import signal
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / 'build/linux-arm64'
RUNNER = BUILD / 'runner-host'
RECORD = '''#!/usr/bin/python3
import json,os,sys,time
from pathlib import Path
Path(os.environ['WINOID_RECORD']).write_text(json.dumps({'args':sys.argv[1:],'loader':os.environ.get('PROOT_LOADER'),'outerLibraryPath':os.environ.get('LD_LIBRARY_PATH'),'environment':dict(os.environ)}))
if os.environ.get('WINOID_WAIT'):time.sleep(60)
sys.exit(int(os.environ.get('WINOID_EXIT','0')))
'''



class RunnerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        BUILD.mkdir(parents=True, exist_ok=True)
        subprocess.run(['gcc', '-std=c11', '-O2', '-Wall', '-Wextra', '-Werror',
                        str(ROOT / 'app/src/main/cpp/gles/arm64-runner.c'), '-o', str(RUNNER)], check=True)

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='linux-runner-')
        self.root = Path(self.temp.name)
        self.native = self.root / 'native'; self.native.mkdir()
        self.linux = self.root / 'ubuntu'; (self.linux / 'bin').mkdir(parents=True)
        self.executable(self.linux / 'bin/bash', '#!/bin/sh\nexit 0\n')
        self.executable(self.native / 'libwinoid_proot.so', RECORD)
        self.core = self.root / 'core'; (self.core / 'lib').mkdir(parents=True)
        self.app = self.root / 'application with spaces'; self.app.mkdir()
        self.executable(self.app / 'start.sh', '#!/bin/sh\nexit 0\n')
        (self.root / 'home').mkdir(); (self.root / 'modules').mkdir()
        self.record = self.root / 'record.json'
        self.session = self.root / 'session'; self.session.mkdir()
        self.env = {'PATH': '/usr/bin:/bin', 'WINOID_ARM64_HOME': str(self.root), 'WINOID_ARM64_ROOT': str(self.core),
                    'WINOID_LINUX_ROOTFS': str(self.linux), 'WINOID_LINUX_NATIVE': str(self.native),
                    'WINOID_APP_DIR': str(self.app), 'WINOID_LINUX_RENDERER': 'software',
                    'WINOID_LINUX_SESSION_DIR': str(self.session), 'WINOID_RECORD': str(self.record)}

    def tearDown(self):
        self.temp.cleanup()

    @staticmethod
    def executable(path, text):
        path.write_text(text); path.chmod(0o700)

    def run_command(self, args, expected=0):
        result = subprocess.run([str(RUNNER), *args], env=self.env, capture_output=True, text=True, timeout=12)
        self.assertEqual(expected, result.returncode, result.stderr)
        return json.loads(self.record.read_text()) if self.record.exists() else None

    def test_linux_arguments_are_literal_and_data_is_outside_image(self):
        data = self.run_command(['run', str(self.app / 'start.sh'), 'a b', '; literal', '$(touch marker)'])
        args = data['args']
        self.assertEqual(['/app/start.sh', 'a b', '; literal', '$(touch marker)'], args[-4:])
        self.assertIn(str(self.app) + ':/app', args)
        self.assertIn(str(self.root / 'home') + ':/home/winoid', args)
        self.assertIn('WINEPREFIX=/home/winoid/wine', args)
        self.assertIn('FEX_ROOTFS=/opt/winoid/modules/rootfs-x86_64', args)
        self.assertIn('GALLIUM_DRIVER=llvmpipe', args)
        self.assertIn('--kill-on-exit', args)
        self.assertIn('-i', args)
        self.assertFalse((self.root / 'marker').exists())

    def test_x11_uses_the_android_server_socket_inside_linux(self):
        x11 = self.root / 'android-x11'
        x11.mkdir()
        self.env['WINOID_LINUX_X11_SOCKET_DIR'] = str(x11)
        data = self.run_command(['run', str(self.app / 'start.sh')])
        self.assertIn(str(x11) + ':/tmp/.X11-unix', data['args'])
        self.assertIn('DISPLAY=:13', data['args'])

    def test_posix_shared_memory_and_machine_identity_are_private_and_persistent(self):
        args = self.run_command(['run', str(self.app / 'start.sh')])['args']
        self.assertLess(args.index('/dev'), args.index(str(self.root / 'shm') + ':/dev/shm'))
        machine_id = self.root / 'machine-id'
        identity = machine_id.read_text()
        self.assertRegex(identity, r'^[0-9a-f]{32}\n$')
        self.assertNotEqual(identity.strip(), '0' * 32)
        self.assertEqual(0o600, machine_id.stat().st_mode & 0o777)
        self.assertEqual(0o700, (self.root / 'shm').stat().st_mode & 0o777)
        self.assertIn(str(machine_id) + ':/etc/machine-id', args)
        self.assertIn(str(machine_id) + ':/var/lib/dbus/machine-id', args)
        self.run_command(['run', str(self.app / 'start.sh')])
        self.assertEqual(identity, machine_id.read_text())
        machine_id.write_text('uninitialized\n')
        self.run_command(['run', str(self.app / 'start.sh')])
        self.assertRegex(machine_id.read_text(), r'^[0-9a-f]{32}\n$')

    def test_wine_global_resources_and_launch_snapshot_are_mapped_together(self):
        global_root = self.root / 'wine-global'
        global_root.mkdir()
        self.env['WINOID_WINE_GLOBAL_HOST'] = str(global_root)
        args = self.run_command(['run', str(self.app / 'start.sh')])['args']
        self.assertIn(str(global_root) + ':/opt/winoid/wine-global', args)
        self.assertIn('WINOID_WINE_GLOBAL=/opt/winoid/wine-global', args)
        self.assertIn('WINOID_WINE_CONFIG=/run/winoid-gpu/wine-global.conf', args)
        self.assertIn('WINEESYNC=0', args)
        self.assertIn('WINEFSYNC=0', args)
        self.assertTrue(next(arg for arg in args if arg.startswith('PATH=')).startswith('PATH=/app/.winoid-wine/bin:'))
        self.env.pop('WINOID_WINE_GLOBAL_HOST')
        args = self.run_command(['run', str(self.app / 'start.sh')])['args']
        self.assertFalse(any(arg.startswith('WINOID_WINE_') for arg in args))
        self.assertNotIn('/app/.winoid-wine/bin', next(arg for arg in args if arg.startswith('PATH=')))

    def test_wine_desktop_size_survives_guest_environment_reset(self):
        self.env['WINOID_WINE_DESKTOP'] = '1600x900'
        args = self.run_command(['run', str(self.app / 'start.sh')])['args']
        self.assertIn('WINOID_WINE_DESKTOP=1600x900', args)

    def test_wine_audio_port_survives_guest_reset_and_rejects_invalid_ports(self):
        self.env['WINOID_WINE_AUDIO_PORT'] = '42853'
        args = self.run_command(['run', str(self.app / 'start.sh')])['args']
        self.assertIn('WINOID_WINE_AUDIO_PORT=42853', args)
        for value in ['0', '1023', '65536', '4713;id', '4713x']:
            self.record.unlink(missing_ok=True)
            self.env['WINOID_WINE_AUDIO_PORT'] = value
            self.run_command(['run', str(self.app / 'start.sh')], 1)
            self.assertFalse(self.record.exists())

    def test_wine_shared_drives_are_binds_outside_the_prefix(self):
        global_root = self.root / 'wine-global'; global_root.mkdir()
        downloads = self.root / 'Download'; downloads.mkdir()
        exagear = self.root / 'exagear'; exagear.mkdir()
        self.env.update(WINOID_WINE_GLOBAL_HOST=str(global_root), WINOID_WINE_DOWNLOAD_HOST=str(downloads), WINOID_WINE_EXAGEAR_HOST=str(exagear))
        args = self.run_command(['run', str(self.app / 'start.sh')])['args']
        self.assertIn(str(downloads) + ':/mnt/Download', args)
        self.assertIn(str(exagear) + ':/mnt/exagear', args)
        self.assertIn('WINOID_WINE_DOWNLOAD=/mnt/Download', args)
        self.assertIn('WINOID_WINE_EXAGEAR=/mnt/exagear', args)

    def test_shell_and_program_inside_rootfs_use_guest_paths(self):
        data = self.run_command(['shell'])
        self.assertEqual(['/bin/bash', '--login'], data['args'][-2:])
        data = self.run_command(['run', str(self.linux / 'bin/bash'), '-c', 'printf literal'])
        self.assertEqual(['/usr/bin/bash', '-c', 'printf literal'] if (self.linux / 'bin').is_symlink() else ['/bin/bash', '-c', 'printf literal'], data['args'][-3:])

    def test_gpu_compatibility_is_direct_and_uses_paired_versions(self):
        self.env.update(WINOID_LINUX_RENDERER='android-compat', WINOID_EXIT='17')
        data = self.run_command(['run', str(self.app / 'start.sh')], 17)
        self.assertIn('MESA_LOADER_DRIVER_OVERRIDE=kgsl', data['args'])
        self.assertIn('MESA_GL_VERSION_OVERRIDE=3.3', data['args'])
        self.assertIn('MESA_GLSL_VERSION_OVERRIDE=330', data['args'])
        self.assertFalse(any(arg.startswith('VTEST_') for arg in data['args']))
        self.assertNotIn('LIBGL_ALWAYS_SOFTWARE=1', data['args'])
        self.assertFalse((self.session / 'gpu.pid').exists())

    def test_direct_android_gpu_uses_paired_gl33_versions(self):
        self.env['WINOID_LINUX_RENDERER'] = 'android'
        data = self.run_command(['run', str(self.app / 'start.sh')])
        self.assertIn('MESA_LOADER_DRIVER_OVERRIDE=kgsl', data['args'])
        self.assertIn('TU_DEBUG=noconform', data['args'])
        self.assertIn('VK_ICD_FILENAMES=/opt/winoid/graphics/mesa/freedreno_icd.aarch64.json', data['args'])
        self.assertIn('LD_LIBRARY_PATH=/opt/winoid/graphics/mesa/lib:/opt/winoid/graphics/lib:/app/lib:/opt/winoid/modules/lib', data['args'])
        self.assertIn('MESA_GL_VERSION_OVERRIDE=3.3', data['args'])
        self.assertIn('MESA_GLSL_VERSION_OVERRIDE=330', data['args'])
        self.assertFalse(any(arg.startswith('GALLIUM_DRIVER=') for arg in data['args']))
        self.assertNotIn('LIBGL_ALWAYS_SOFTWARE=1', data['args'])

    def test_zink_selects_the_supplied_turnip_without_socket_transport(self):
        self.env['WINOID_LINUX_RENDERER'] = 'zink'
        data = self.run_command(['run', str(self.app / 'start.sh')])
        self.assertIn('MESA_LOADER_DRIVER_OVERRIDE=zink', data['args'])
        self.assertIn('GALLIUM_DRIVER=zink', data['args'])
        self.assertIn('VK_DRIVER_FILES=/opt/winoid/graphics/mesa/freedreno_icd.aarch64.json', data['args'])
        self.assertFalse(any(arg.startswith('VTEST_') for arg in data['args']))
        self.assertNotIn('LIBGL_ALWAYS_SOFTWARE=1', data['args'])

    def test_virpipe_modes_do_not_inject_direct_or_cpu_drivers(self):
        for mode in ('gles-system', 'zink-system', 'zink-custom'):
            self.env['WINOID_LINUX_RENDERER'] = mode
            args = self.run_command(['run', str(self.app / 'start.sh')])['args']
            self.assertIn('WINOID_LINUX_RENDERER=' + mode, args)
            self.assertIn('GALLIUM_DRIVER=virpipe', args)
            self.assertIn('VTEST_SOCKET_NAME=/run/winoid-gpu/gpu.sock', args)
            self.assertIn(str(self.session) + ':/run/winoid-gpu', args)
            self.assertNotIn('GALLIUM_DRIVER=llvmpipe', args)
            self.assertFalse(any(s.startswith(('MESA_LOADER_DRIVER_OVERRIDE=', 'VK_DRIVER_FILES=')) for s in args))

    def test_explicit_direct_transport_does_not_convert_system_or_custom_drivers(self):
        driver = self.root / 'driver'
        driver.mkdir()
        for mode in ('gles-system', 'zink-system', 'zink-custom'):
            self.env.update(WINOID_LINUX_RENDERER=mode, WINOID_LINUX_GPU_TRANSPORT='direct',
                            WINOID_WINE_DRIVER_HOST=str(driver))
            args = self.run_command(['run', str(self.app / 'start.sh')])['args']
            self.assertIn('WINOID_LINUX_RENDERER=' + mode, args)
            self.assertIn('WINOID_LINUX_GPU_TRANSPORT=direct', args)
            self.assertIn(str(driver) + ':/opt/winoid/wine-driver', args)
            self.assertFalse(any(arg.startswith(('VTEST_', 'VK_DRIVER_FILES=', 'VK_ICD_FILENAMES=')) for arg in args))
            self.assertNotIn('GALLIUM_DRIVER=virpipe', args)
            self.assertNotIn('GALLIUM_DRIVER=llvmpipe', args)
            if mode != 'gles-system':
                self.assertIn('GALLIUM_DRIVER=zink', args)

    def test_mesa_virpipe_transport_is_separate_from_presentation(self):
        x11 = self.root / 'x11'
        x11.mkdir()
        self.env['WINOID_LINUX_GPU_TRANSPORT'] = 'virpipe'
        for presentation, mode in [('x11', 'android'), ('native', 'zink')]:
            self.env.update(WINOID_LINUX_RENDERER=mode, WINOID_LINUX_PRESENTATION=presentation)
            if presentation == 'x11':
                self.env['WINOID_LINUX_X11_SOCKET_DIR'] = str(x11)
                launch_args = []
            else:
                self.env.pop('WINOID_LINUX_X11_SOCKET_DIR')
                launch_args = ['1000', '700']
            args = self.run_command(['run', str(self.app / 'start.sh'), *launch_args])['args']
            self.assertIn('WINOID_LINUX_PRESENTATION=' + presentation, args)
            self.assertIn('WINOID_LINUX_RENDERER=' + mode, args)
            self.assertIn('GALLIUM_DRIVER=virpipe', args)
            self.assertIn('VTEST_SOCKET_NAME=/run/winoid-gpu/gpu.sock', args)
            self.assertEqual(presentation == 'x11', str(x11) + ':/tmp/.X11-unix' in args)
            self.assertEqual(['/app/start.sh', *launch_args], args[-1-len(launch_args):])
            self.assertFalse(any(s.startswith(('MESA_GL_VERSION_OVERRIDE=', 'MESA_LOADER_DRIVER_OVERRIDE=', 'VK_DRIVER_FILES=')) for s in args))

    def test_cancellation_ends_the_program(self):
        self.env.update(WINOID_LINUX_RENDERER='android', WINOID_WAIT='1')
        child = subprocess.Popen([str(RUNNER), 'run', str(self.app / 'start.sh')], env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        try:
            for _ in range(100):
                if self.record.exists(): break
                time.sleep(.025)
            self.assertTrue(self.record.exists())
            child.terminate(); child.communicate(timeout=5)
            self.assertEqual(128 + signal.SIGTERM, child.returncode)
            self.assertFalse((self.session / 'gpu.pid').exists())
        finally:
            if child.poll() is None: child.kill(); child.communicate()

    def test_explicit_native_path_preserves_fast_loader(self):
        elf = self.app / 'program'
        elf.write_bytes(b'\x7fELF' + bytes(14) + bytes([183, 0]))
        self.executable(self.core / 'lib/ld-linux-aarch64.so.1', RECORD)
        data = self.run_command(['native', str(elf), 'literal argument'])
        self.assertEqual('--inhibit-cache', data['args'][0])
        self.assertEqual([str(elf), 'literal argument'], data['args'][-2:])
        self.assertIsNone(data['outerLibraryPath'])
        self.assertNotIn('-r', data['args'])

    def test_native_zink_resolves_mesa_and_clears_inherited_driver(self):
        self.env.update(WINOID_LINUX_RENDERER='zink', LIBGL_ALWAYS_SOFTWARE='1', GALLIUM_DRIVER='llvmpipe',
                        VK_DRIVER_FILES='/wrong/icd.json', MESA_GL_VERSION_OVERRIDE='4.6', VTEST_SOCKET_NAME='/wrong/socket')
        elf = self.app / 'program'
        elf.write_bytes(b'\x7fELF' + bytes(14) + bytes([183, 0]))
        self.executable(self.core / 'lib/ld-linux-aarch64.so.1', RECORD)
        data = self.run_command(['native', str(elf)])
        env = data['environment']
        graphics = str(self.linux / 'opt/winoid/graphics')
        self.assertTrue(data['args'][data['args'].index('--library-path')+1].startswith(graphics+'/mesa/lib:'+graphics+'/lib:'))
        self.assertEqual('zink', env['GALLIUM_DRIVER'])
        self.assertEqual('zink', env['MESA_LOADER_DRIVER_OVERRIDE'])
        self.assertEqual(graphics+'/mesa/lib/dri', env['LIBGL_DRIVERS_PATH'])
        self.assertEqual(graphics+'/mesa/freedreno_icd.aarch64.json', env['VK_DRIVER_FILES'])
        self.assertFalse(any(key in env for key in ['LIBGL_ALWAYS_SOFTWARE','MESA_GL_VERSION_OVERRIDE','VTEST_SOCKET_NAME','LD_LIBRARY_PATH']))

    def test_bionic_rejects_glibc_instead_of_loading_system_driver_in_it(self):
        elf=self.app/'glibc-program'
        elf.write_bytes(b'\x7fELF'+bytes(14)+bytes([183,0]))
        self.run_command(['bionic',str(elf)],1)
        self.assertFalse(self.record.exists())

    def test_native_android_gpu_applies_both_version_overrides(self):
        self.env['WINOID_LINUX_RENDERER']='android'
        elf=self.app/'program'; elf.write_bytes(b'\x7fELF'+bytes(14)+bytes([183,0]))
        self.executable(self.core/'lib/ld-linux-aarch64.so.1',RECORD)
        env=self.run_command(['native',str(elf)])['environment']
        self.assertEqual('kgsl',env['MESA_LOADER_DRIVER_OVERRIDE'])
        self.assertEqual('3.3',env['MESA_GL_VERSION_OVERRIDE'])
        self.assertEqual('330',env['MESA_GLSL_VERSION_OVERRIDE'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
