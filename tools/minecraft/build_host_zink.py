#!/usr/bin/env python3
"""Build the same Zink-only Mesa for Linux regression on software Vulkan.

This tests desktop GL and dispatch, not the Android driver or Bionic ABI.
"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
from build_zink import ROOT, SOURCES, OPTIONS, PATCHES

work = ROOT / 'build/minecraft-zink-host'
work.mkdir(parents=True, exist_ok=True)
info = json.loads((SOURCES / 'zink-source.json').read_text())
archive = SOURCES / 'mesa.tar.xz'
assert hashlib.sha256(archive.read_bytes()).hexdigest() == info['sha256']
shutil.rmtree(work / 'source', ignore_errors=True)
with tarfile.open(archive) as stream:
    stream.extractall(work / 'source', filter='data')
source = work / 'source' / ('mesa-' + info['version'])
for patch in PATCHES:
    subprocess.run(['patch', '-p1', '-i', str(SOURCES / patch)], cwd=source, check=True)
pc = work / 'pkgconfig'
pc.mkdir(exist_ok=True)
(pc / 'zlib.pc').write_text('Name: zlib\nDescription: host zlib\nVersion: 1.2.13\nLibs: -lz\n')
env = {**os.environ, 'CC': 'clang-19', 'CXX': 'clang++-19',
       'PKG_CONFIG': str(ROOT / 'build/minecraft-gpu/pkgconf-build/pkgconf'), 'PKG_CONFIG_LIBDIR': str(pc)}
build = work / 'native'
subprocess.run(['python3', '-m', 'mesonbuild.mesonmain', 'setup', '--wipe', str(build), str(source),
                '-Dbuildtype=release', '-Db_ndebug=true', *OPTIONS], env=env, check=True)
subprocess.run(['ninja', '-C', str(build), '-j3', 'src/gallium/targets/osmesa/libwinoid_zink.so'], env=env, check=True)
