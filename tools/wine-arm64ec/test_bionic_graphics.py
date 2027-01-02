import os
from itertools import product
from pathlib import Path
import shlex
import subprocess
import tempfile
import unittest

from test_bionic import executable, module

HERE = Path(__file__).resolve().parent
component = module('build-component')


class BionicGraphicsTest(unittest.TestCase):
    def test_routes_survive_the_shared_wine_loader(self):
        with tempfile.TemporaryDirectory(prefix='wine gpu ') as temporary:
            root = Path(temporary)
            frames = root / 'session'
            frames.mkdir()
            icds = root / 'usr/share/vulkan/icd.d'
            icds.mkdir(parents=True)
            turnip = icds / 'freedreno_icd.aarch64.json'
            turnip.write_text('{}')
            for (renderer, source), transport in product([('zink', 'turnip'), ('zink-system', 'system'),
                                     ('gles-system', 'system'), ('zink-custom', 'custom'),
                                     ('android', 'turnip'), ('software', 'software'), ('auto', 'turnip')], ('direct', 'virpipe')):
                with self.subTest(renderer=renderer, transport=transport):
                    selected = root / (source + '-icd.json')
                    values = {'WINOID_WINE_VULKAN_SOURCE': source}
                    if source in ('system', 'custom'):
                        values.update(WINOID_WINE_VULKAN_ICD=str(selected),
                                      WINOID_WINE_DRIVER_LIBRARY_PATH=str(root / 'driver libs'),
                                      ADRENOTOOLS_DRIVER_NAME='vulkan.custom.so')
                    (frames / 'wine-vulkan.conf').write_text(''.join(
                        'export ' + key + '=' + shlex.quote(value) + chr(10) for key, value in values.items()))
                    environment = dict(os.environ, WINOID_BIONIC_ROOT=str(root), WINOID_FRAME_DIR=str(frames),
                                       WINOID_WINE_APP=str(HERE), WINOID_RUNTIME_ABI='bionic-aarch64',
                                       WINOID_LINUX_RENDERER=renderer, WINOID_LINUX_GPU_TRANSPORT=transport, WINOID_BIONIC_LIBRARY_PATH='/native:/bionic/lib',
                                       LIBGL_ALWAYS_SOFTWARE='1', GALLIUM_DRIVER='virpipe',
                                       VK_DRIVER_FILES='/glibc/turnip.json')
                    script = shlex.quote(str(HERE.parent / 'wine-global/vulkan.sh'))
                    result = subprocess.run(['/bin/sh', '-eu', '-c', '. ' + script + '; . ' + script + '; env'],
                                            env=environment, text=True, capture_output=True, check=True)
                    output = dict(line.split('=', 1) for line in result.stdout.splitlines() if '=' in line)
                    bridged = renderer != 'software' and (transport == 'virpipe' or renderer == 'gles-system')
                    gallium = 'virpipe' if bridged else 'freedreno' if renderer == 'android' else 'softpipe' if renderer == 'software' else 'zink'
                    self.assertEqual(gallium, output['GALLIUM_DRIVER'])
                    self.assertEqual(str(frames / 'gpu.sock') if bridged else None, output.get('VTEST_SOCKET_NAME'))
                    self.assertEqual('virgl' if bridged else 'software' if renderer == 'software' else 'direct', output['WINOID_WINE_GL'])
                    self.assertEqual('1' if renderer == 'software' or bridged else None, output.get('LIBGL_ALWAYS_SOFTWARE'))
                    self.assertEqual(str(selected) if source in ('system', 'custom') else
                                     str(turnip) if source == 'turnip' else str(frames / 'missing-software-icd.json'),
                                     output['VK_DRIVER_FILES'])
                    self.assertEqual('/native:/bionic/lib' + (':' + str(root / 'driver libs') if source in ('system', 'custom') else ''),
                                     output['LD_LIBRARY_PATH'])

    def test_box64_guest_libraries_are_separate_from_bionic_host_libraries(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary) / 'host'
            guests = Path(temporary) / 'guests'
            libraries = root / 'usr/lib'
            libraries.mkdir(parents=True)
            (libraries / 'libc++_shared.so').write_bytes(executable())
            for name in ['aarch64-linux-gnu', 'x86_64-linux-gnu', 'box64-x86_64-linux-gnu']:
                (libraries / name).mkdir()
                (libraries / name / 'libc.so.6').write_bytes(b'guest libc')
            (libraries / 'ld-linux-aarch64.so.1').symlink_to('aarch64-linux-gnu/libc.so.6')
            component.split_guests(root, guests)
            self.assertEqual(['libc++_shared.so'], sorted(p.name for p in libraries.iterdir()))
            self.assertTrue((guests / 'usr/lib/ld-linux-aarch64.so.1').exists())
            self.assertTrue((guests / 'usr/lib/x86_64-linux-gnu/libc.so.6').is_file())


if __name__ == '__main__':
    unittest.main()
