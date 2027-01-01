"""Bundle PulseAudio, its real pipe sink and their complete ELF dependency closure."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess


def stage(app):
    executable = Path(shutil.which('pulseaudio') or '/usr/bin/pulseaudio')
    modules = list(Path('/usr/lib').glob('**/module-pipe-sink.so'))
    if not executable.is_file() or len(modules) != 1:
        raise RuntimeError('Install pulseaudio on the build host')
    output = app / 'audio'
    for directory in ['bin', 'lib', 'modules', 'notices']:
        (output / directory).mkdir(parents=True, exist_ok=True)
    pending = [executable, modules[0], modules[0].with_name('module-native-protocol-unix.so'),
               modules[0].with_name('module-native-protocol-tcp.so')]
    inventory = {}
    # The shared Ubuntu runtime owns glibc. Never replace its ABI with a copy.
    provided = {'libc.so.6', 'libm.so.6', 'libdl.so.2', 'libpthread.so.0',
                'librt.so.1', 'libresolv.so.2', 'ld-linux-aarch64.so.1'}
    packages = set()
    while pending:
        source = pending.pop()
        relative = ('bin/' if source == executable else 'modules/' if source.parent == modules[0].parent else 'lib/') + source.name
        if relative in inventory:
            continue
        data = source.read_bytes()
        if data[:4] != b'\x7fELF' or int.from_bytes(data[18:20], 'little') != 183:
            raise RuntimeError(f'Expected ARM64 ELF: {source}')
        target = output / relative
        target.unlink(missing_ok=True)
        target.write_bytes(data)
        target.chmod(0o755)
        inventory[relative] = hashlib.sha256(data).hexdigest()
        dependencies = subprocess.check_output(['ldd', str(source)], text=True)
        if 'not found' in dependencies:
            raise RuntimeError(f'Missing audio dependency for {source}: {dependencies}')
        for name, path in re.findall(r'^\s*(\S+) => (/\S+)', dependencies, re.M):
            if name not in provided:
                pending.append(Path(path))
        owner = subprocess.run(['dpkg-query', '-S', str(source)], text=True, capture_output=True)
        if owner.returncode == 0:
            packages.add(owner.stdout.split(': /')[0].split(':')[0])
    for package in sorted(packages):
        license_file = Path('/usr/share/doc') / package / 'copyright'
        if license_file.is_file():
            shutil.copyfile(license_file, output / 'notices' / (package + '.txt'))
    (output / 'libraries.json').write_text(json.dumps(inventory, sort_keys=True, indent=2) + '\n')
    (output / 'notices/packages.txt').write_text(subprocess.check_output(
        ['dpkg-query', '-W', *sorted(packages)], text=True))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('app', type=Path)
    stage(parser.parse_args().app)
