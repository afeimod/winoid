import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent


class BionicStartTest(unittest.TestCase):
    def test_both_flavors_forward_arguments_resolution_and_input_in_both_presentations(self):
        for flavor in ('wine', 'proton10'):
            for presentation in ('x11', 'native'):
                with self.subTest(flavor=flavor, presentation=presentation), tempfile.TemporaryDirectory() as temporary:
                    root = Path(temporary)
                    prefix = root / 'rootfs/usr'
                    binary = prefix / 'bin'
                    binary.mkdir(parents=True)
                    wine = prefix / 'opt/bin'
                    wine.mkdir(parents=True)
                    session = root / 'session'
                    session.mkdir()
                    (session / 'frames').touch()
                    for name in ('sed', 'mkdir', 'sleep', 'cat'):
                        (binary / name).symlink_to(shutil.which(name))
                    for name in ('bionic-start.sh', 'bionic-graphics.sh'):
                        shutil.copyfile(HERE / name, root / name)
                    (root / 'bionic-runtime.json').write_text(json.dumps({'flavor': flavor}))
                    (session / 'wine-global.conf').write_text('export WINOID_WINE_LOCALE=C.UTF-8 WINOID_WINE_OVERRIDES=\n')
                    launch = root / 'launch.sh'
                    launch.write_text('#!/bin/sh\nprintf "DOWNLOAD=%s\\nEXAGEAR=%s\\n" "$WINOID_WINE_DOWNLOAD" "$WINOID_WINE_EXAGEAR"\nprintf "PREFIX=%s\\nDESKTOP=%s\\n" "$WINEPREFIX" "$WINE_DESKTOP"\n'
                                      'printf "ARG=%s\\n" "$@"\nread -r input\nprintf "INPUT=%s\\n" "$input"\nexit 23\n')
                    helper = binary / 'winoid-wine-display'
                    helper.write_text('#!/bin/sh\nprintf "CAPTURE=%s,%s,%s\\n" "$2" "$3" "$4"\nshift 4\nexec "$@"\n')
                    helper.chmod(0o700)
                    server = wine / 'wineserver'
                    server.write_text('#!/bin/sh\nif [ "$1" = -k ]; then exit 0; fi\n[ -d "$WINEPREFIX" ] || exit 71\n: > "$WINEPREFIX/server-started"\nexec ' + shutil.which('sleep') + ' 60\n')
                    server.chmod(0o700)
                    audio = binary / 'pulseaudio'
                    audio.write_text('#!/usr/bin/python3\nimport os, signal, socket\n'
                                     'server = socket.socket(socket.AF_UNIX)\n'
                                     'server.bind(os.environ["PULSE_RUNTIME_PATH"] + "/native")\nsignal.pause()\n')
                    audio.chmod(0o700)
                    environment = dict(os.environ, HOME=temporary, WINOID_BIONIC_ROOT=str(root / 'rootfs'),
                                       WINOID_LINUX_NATIVE=str(root), WINOID_LINUX_SESSION_DIR=str(session),
                                       WINOID_WINE_GLOBAL_HOST=str(root), WINOID_WINE_SHELL='/bin/sh',
                                       WINOID_WINE_DOWNLOAD_HOST=str(root / 'Download folder'), WINOID_WINE_EXAGEAR_HOST=str(root / 'exagear'),
                                       WINOID_WINE_DESKTOP='1343x813', WINOID_LINUX_PRESENTATION=presentation,
                                       WINOID_LINUX_RENDERER='software')
                    arguments = ['custom argument', 'second; literal']
                    if presentation == 'native':
                        arguments += ['1343', '813']
                    result = subprocess.run(['/bin/sh', root / 'bionic-start.sh', *arguments],
                                            input='input probe\n', text=True, capture_output=True,
                                            env=environment, timeout=10)
                    self.assertEqual(23, result.returncode, result.stdout + result.stderr)
                    self.assertIn(f'PREFIX={root}/.winoid-{flavor}-bionic-arm64ec\n', result.stdout)
                    self.assertIn('DESKTOP=1343x813\n', result.stdout)
                    self.assertIn(f'DOWNLOAD={root}/Download folder\nEXAGEAR={root}/exagear\n', result.stdout)
                    self.assertTrue((root / f'.winoid-{flavor}-bionic-arm64ec/server-started').is_file())
                    self.assertIn('ARG=custom argument\nARG=second; literal\n', result.stdout)
                    self.assertIn('INPUT=input probe\n', result.stdout)
                    self.assertEqual(presentation == 'native', 'CAPTURE=1343,813,--fixed-size\n' in result.stdout)


if __name__ == '__main__':
    unittest.main()
