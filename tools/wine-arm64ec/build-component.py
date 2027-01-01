#!/usr/bin/env python3
"""Build standalone Bionic Mesa/Box64 archives from the same LinBox recipes."""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess

HERE = Path(__file__).resolve().parent


def load(name):
    spec = importlib.util.spec_from_file_location(name.replace('-', '_'), HERE / (name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


build = load('build-bionic')
check = load('check-bionic')


def archive(root, name, output):
    target = output / (name + '.tar.zst')
    build.run('tar', '--hard-dereference', '--zstd', '-cf', target, '-C', root, 'usr')
    target.with_name(target.name + '.sha256').write_text(f'{build.sha256(target)}  {target.name}\n')
    return target


def split_guests(root, destination):
    """Box64's reference dependencies include guest ABIs, never host libraries."""
    guests = {'aarch64-linux-gnu', 'x86_64-linux-gnu', 'box64-x86_64-linux-gnu'}
    source = root / 'usr/lib'
    for path in sorted(source.iterdir()):
        # Include loader aliases pointing into those compatibility directories.
        if path.name in guests or (path.is_symlink() and os.readlink(path).split('/')[0] in guests):
            target = destination / 'usr/lib' / path.name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(path, target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('component', choices=['mesa', 'box64'])
    parser.add_argument('--ref', required=True, help='Upstream tag or branch; resolved commit is recorded in build-info.json')
    args = parser.parse_args()
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._/+-]{0,159}', args.ref) or '..' in args.ref:
        parser.error('Invalid source ref')
    if platform.system() != 'Linux' or platform.machine() != 'x86_64':
        parser.error('The reference NDK r29 toolchain requires Linux x86_64')
    work = build.ROOT / 'build/bionic-components' / args.component
    work.mkdir(parents=True, exist_ok=True)
    recipe = build.configure_reference(work)
    environment = dict(os.environ)
    environment['LINBOX_' + args.component.upper() + '_REF'] = args.ref
    # Box64's NDK executable needs the native C++ runtime as well as its
    # separate x86/ARM glibc compatibility directories from the reference.
    targets = args.component if args.component == 'mesa' else 'libc++ libandroid-shmem box64'
    build.run('bash', recipe / 'build-rootfs-arch.sh', '--arch', 'aarch64', '--build', targets, env=environment)
    export = work / 'export'
    shutil.rmtree(export, ignore_errors=True)
    build.run('bash', recipe / 'make-rootfs.sh', '--export', export, '--arch', 'aarch64', '--lite')
    root = export / Path(build.PREFIX).relative_to('/').parent
    output = build.ROOT / 'build/bionic-dist'
    output.mkdir(parents=True, exist_ok=True)
    label = f'winoid-{args.component}-{args.ref.replace("/", "_")}-aarch64-bionic'
    if args.component == 'box64':
        guests = work / 'guest-libs'
        shutil.rmtree(guests, ignore_errors=True)
        split_guests(root, guests)
        if guests.exists():
            archive(guests, label + '-guest-libs', output)
    check.check(root, component=args.component)
    source = recipe / 'src' / args.component
    commit = subprocess.check_output(['git', '-C', source, 'rev-parse', 'HEAD'], text=True).strip()
    record = root / 'usr/share/winoid' / (args.component + '-build-info.json')
    record.parent.mkdir(parents=True, exist_ok=True)
    record.write_text(json.dumps({'component': args.component, 'ref': args.ref, 'commit': commit,
                                 'libc': 'bionic', 'arch': 'aarch64', 'api': 28,
                                 'prefix': build.PREFIX}, indent=2) + '\n')
    print(archive(root, label, output), flush=True)


if __name__ == '__main__':
    main()
