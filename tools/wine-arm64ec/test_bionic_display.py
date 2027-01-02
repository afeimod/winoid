import mmap
import os
from pathlib import Path
import select
import shutil
import struct
import subprocess
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[2]


@unittest.skipUnless(shutil.which('Xvfb') and shutil.which('xmessage'), 'Requires Xvfb and xmessage')
class BionicDisplayTest(unittest.TestCase):
    def test_existing_server_delivers_frames_and_keyboard_without_starting_another_server(self):
        with tempfile.TemporaryDirectory() as temporary:
            session = Path(temporary)
            helper = session / 'display'
            subprocess.run(['gcc', '-std=gnu11', '-O2', '-Wall', '-Wextra', '-Werror',
                            '-DWINOID_BIONIC_DISPLAY', ROOT / 'tools/linboxweb/display.c',
                            '-lX11', '-l:libXdamage.so.1', '-l:libXtst.so.6', '-l:libXrandr.so.2',
                            '-o', helper], check=True)
            with (session / 'frames').open('w+b') as buffer:
                buffer.truncate(4096 + 3 * 2560 * 1600 * 4)
                with mmap.mmap(buffer.fileno(), 0) as frames:
                    reading, writing = os.pipe()
                    server = subprocess.Popen(['Xvfb', '-displayfd', str(writing), '-screen', '0',
                                               '1024x768x24', '-nolisten', 'tcp'], pass_fds=(writing,),
                                              stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                    os.close(writing)
                    program = None
                    try:
                        self.assertTrue(select.select([reading], [], [], 10)[0], 'Xvfb startup timed out')
                        with os.fdopen(reading) as display_number:
                            display = ':' + display_number.readline().strip()
                        environment = dict(os.environ, DISPLAY=display, WINOID_WINE_CAPTURE='1')
                        with (session / 'display.log').open('w+') as log:
                            program = subprocess.Popen([helper, session, '800', '600', '--fixed-size',
                                                        shutil.which('xmessage'), '-buttons', 'Done:0',
                                                        '-default', 'Done', '-geometry', '780x580+0+0',
                                                        'Wine native display regression'], env=environment,
                                                       stdin=subprocess.PIPE, stdout=log, stderr=log)
                            deadline = time.monotonic() + 10
                            painted = False
                            slot = 0
                            while time.monotonic() < deadline and program.poll() is None:
                                if struct.unpack_from('<I', frames, slot * 64)[0] != 2:
                                    time.sleep(.01)
                                    continue
                                self.assertEqual((800, 600), struct.unpack_from('<II', frames, slot * 64 + 4))
                                offset = 4096 + slot * 2560 * 1600 * 4
                                pixels = frames[offset:offset + 800 * 600 * 4]
                                painted = any(pixels[0::4]) or any(pixels[1::4]) or any(pixels[2::4])
                                struct.pack_into('<I', frames, slot * 64, 0)
                                slot = (slot + 1) % 3
                                if painted:
                                    break
                            log.flush()
                            self.assertTrue(painted, (session / 'display.log').read_text())
                            program.stdin.write(b'K 65293 0\n')
                            program.stdin.flush()
                            self.assertEqual(0, program.wait(timeout=10), (session / 'display.log').read_text())
                            self.assertIsNone(server.poll())
                    finally:
                        if program is not None:
                            if program.poll() is None:
                                program.terminate()
                                program.wait(timeout=5)
                            program.stdin.close()
                        server.terminate()
                        server.wait(timeout=5)


if __name__ == '__main__':
    unittest.main()
