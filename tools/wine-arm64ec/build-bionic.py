#!/usr/bin/env python3
"""Build LinBox's Bionic ARM64EC recipe and its complete Android dependency tree."""
import argparse
import hashlib
import os
from pathlib import Path
import platform
import shlex
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
REFERENCE = ROOT / 'third_party/linbox-bionic'
PREFIX = '/data/data/com.winoid/files/rootfs/usr'
SOURCES = {
    'wine': ('11.0', 'https://dl.winehq.org/wine/source/11.0/wine-11.0.tar.xz',
             'c07a6857933c1fc60dff5448d79f39c92481c1e9db5aa628db9d0358446e0701'),
    'proton10': ('10.0', 'https://codeload.github.com/ValveSoftware/wine/tar.gz/b8fdff8e1f855b5276ec4ddca0f31b2792554322',
                 'c4109981a732da9a575f5090f198bcd47540136e0aaec7a430661c89d68e4342'),
}


def run(*args, **kwargs):
    subprocess.run(list(map(str, args)), check=True, **kwargs)


def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def configure_reference(work):
    """Use the same Android ABI and fixed paths for Wine, Mesa and Box64."""
    recipe = work / 'rootfs'
    shutil.copytree(REFERENCE, recipe, dirs_exist_ok=True)
    # The Bionic client must support the same optional VirGL transport as glibc.
    mesa = recipe / 'projects/mesa/build.sh'
    content = mesa.read_text()
    before = '-Dgallium-drivers=softpipe,freedreno,zink '
    if before not in content:
        raise ValueError('Reference Mesa Gallium configuration changed')
    mesa.write_text(content.replace(before, '-Dgallium-drivers=softpipe,freedreno,zink,virgl '))
    (recipe / 'custom.conf').write_text(f'''# Winoid layout; reference dependencies and patches are retained.
. "${{wsDir}}/default.conf"
prefix="{PREFIX}"
rootfsBase="/data/data/com.winoid/files/rootfs"
rootfsHome="/data/data/com.winoid/files/rootfs/home"
appPrefix="/data/data/com.winoid/files/usr"
api="28"
''')
    return recipe


def configure(work, flavor):
    """Keep the supplied reference immutable; configure a separate build workspace."""
    recipe = configure_reference(work)
    xtst = recipe / 'projects/libXtst'
    xtst.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(Path(__file__).with_name('bionic-libxtst.sh'), xtst / 'build.sh')
    if flavor == 'wine':
        # Complete the Wine 11.0 suspend pipeline before the reference's
        # Wine 9/10 hunks can leave its exports without implementations.
        shutil.copyfile(Path(__file__).with_name('wine11-thread-suspend.patch'),
                        recipe / 'projects/hangover-wine/0023-wine11-suspend.patch.beforehostbuild')
    elif flavor == 'proton10':
        # The pinned Valve tree also needs its x86-only C++ stubs restricted
        # before the host tools parse PE exports, independently of Unix libc.
        shutil.copyfile(Path(__file__).with_name('proton10-arm64-wdscore.patch'),
                        recipe / 'projects/hangover-wine/0023-wdscore-i386.patch.beforehostbuild')
    version, url, checksum = SOURCES[flavor]
    archive = work / 'wine-source.tar'
    if not archive.is_file():
        partial = archive.with_suffix('.part')
        run('curl', '-fL', '--retry', '3', url, '-o', partial)
        if sha256(partial) != checksum:
            raise ValueError('Wine source checksum mismatch')
        partial.replace(archive)
    if sha256(archive) != checksum:
        raise ValueError('Wine source checksum mismatch')
    wine_recipe = recipe / 'projects/hangover-wine/build.sh'
    content = wine_recipe.read_text().replace('urlType="tar"', 'urlType="others"', 1)
    content += '\ndeps="$deps libXdamage libXtst"\n'
    content += '\ncustom_url() {\n  mkdir -p "${srcDir}/${pjName}"\n  tar -xf ' + shlex.quote(str(archive)) + ' --strip-components=1 -C "${srcDir}/${pjName}"\n}\n'
    wine_recipe.write_text(content)
    return recipe, version


def build_display(recipe, rootfs):
    compiler = recipe / 'ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang'
    output = rootfs / 'usr/bin/winoid-wine-display'
    output.parent.mkdir(parents=True, exist_ok=True)
    run(compiler, '-std=gnu11', '-O2', '-Wall', '-Wextra', '-Werror', '-DWINOID_BIONIC_DISPLAY',
        '-fPIE', '-pie', '-Wl,-z,max-page-size=16384', '-I' + PREFIX + '/include', '-L' + PREFIX + '/lib',
        '-Wl,-rpath-link,' + PREFIX + '/lib', ROOT / 'tools/linboxweb/display.c',
        '-lX11', '-lXdamage', '-lXtst', '-lXrandr', '-o', output)


def package(work, recipe, flavor, version):
    export = work / 'export'
    if export.exists():
        shutil.rmtree(export)
    run('bash', recipe / 'make-rootfs.sh', '--export', export, '--arch', 'aarch64', '--lite')
    rootfs = export / PREFIX.lstrip('/')
    rootfs = rootfs.parent
    if not (rootfs / 'usr/opt').is_dir():
        raise ValueError('Missing reference Wine installation: ' + str(export))
    build_display(recipe, rootfs)
    run(sys.executable, ROOT / 'tools/wine-arm64ec/check-bionic.py', rootfs)
    out = ROOT / 'build/wine-dist'
    out.mkdir(parents=True, exist_ok=True)
    name = f'{flavor}-{version}-arm64ec-bionic.tar.zst'
    temporary = out / ('.' + name)
    run('tar', '--hard-dereference', '--zstd', '-cf', temporary, '-C', rootfs, 'usr')
    temporary.replace(out / name)
    (out / (name + '.sha256')).write_text(f'{sha256(out / name)}  {name}\n')
    print(out / name, flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--package-only', action='store_true')
    args = parser.parse_args()
    flavor = os.environ.get('WINE_FLAVOR', 'wine')
    if flavor not in SOURCES:
        parser.error('WINE_FLAVOR must be wine or proton10')
    # Never silently substitute a native glibc compiler for Android NDK.
    if platform.system() != 'Linux' or platform.machine() != 'x86_64':
        parser.error('LinBox Bionic cross-build requires Linux x86_64 (NDK r29 + llvm-mingw). Use the Wine Bionic workflow.')
    work = ROOT / 'build/wine-bionic' / flavor
    work.mkdir(parents=True, exist_ok=True)
    recipe, version = configure(work, flavor)
    env = dict(os.environ, LINBOX_HANGOVER_TAG=version, LINBOX_WINE_LABEL=f'{flavor}-{version}')
    if not args.package_only:
        run('bash', recipe / 'build-rootfs-arch.sh', '--arch', 'aarch64', '--build', 'hangover-wine', env=env)
    package(work, recipe, flavor, version)


if __name__ == '__main__':
    main()
