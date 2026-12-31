#!/usr/bin/env python3
"""Reject APKs missing zstd JNI or carrying desktop ELF binaries as Android JNI."""
import argparse
import hashlib
import json
import re
import subprocess
import tempfile
import zipfile
from pathlib import Path

LIBRARY = 'libzstd-jni-1.5.6-3.so'
MACHINES = {'arm64-v8a': (2, 183), 'armeabi-v7a': (1, 40), 'x86': (1, 3), 'x86_64': (2, 62)}


def verify(apk):
    result = {}
    with zipfile.ZipFile(apk) as archive, tempfile.TemporaryDirectory(prefix='winoid-zstd-check-') as directory:
        names = archive.namelist()
        abis = {name.split('/')[1] for name in names if name.startswith('lib/') and name.endswith('.so')}
        assert 'arm64-v8a' in abis, 'APK is missing the supported ARM64 ABI'
        for abi in sorted(abis):
            entry = 'lib/' + abi + '/' + LIBRARY
            assert entry in names, 'Missing Android zstd JNI: ' + entry
            variants = [name for name in names if name.startswith('lib/' + abi + '/libzstd-jni-')]
            assert variants == [entry], 'Conflicting zstd JNI versions: ' + repr(variants)
            data = archive.read(entry)
            elf_class, machine = MACHINES[abi]
            assert data[:4] == b'\x7fELF' and data[4] == elf_class and data[5] == 1, entry
            assert int.from_bytes(data[18:20], 'little') == machine, entry
            path = Path(directory) / LIBRARY
            path.write_bytes(data)
            dynamic = subprocess.check_output(['readelf', '-d', str(path)], text=True)
            needed = re.findall(r'\(NEEDED\).*?\[(.*?)\]', dynamic)
            assert 'libc.so' in needed and not any(name.endswith('.so.6') for name in needed), (entry, needed)
            symbols = subprocess.check_output(['readelf', '-Ws', str(path)], text=True)
            assert 'Java_com_github_luben_zstd_ZstdInputStreamNoFinalizer_createDStream' in symbols, entry
            result[abi] = dict(size=len(data), sha256=hashlib.sha256(data).hexdigest(), needed=needed, androidBionic=True)
        descriptor = b'Lcom/github/luben/zstd/ZstdInputStreamNoFinalizer;'
        assert any(descriptor in archive.read(name) for name in names if re.fullmatch(r'classes[0-9]*\.dex', name)), 'Missing zstd stream class in APK DEX'
    return dict(library=LIBRARY, abis=result, javaStreamClassPresent=True,
                scope='APK packaging, ELF architecture, Bionic dependencies and JNI symbols; device execution is a separate check.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    report = json.dumps(verify(args.apk), indent=2) + '\n'
    if args.output:
        args.output.write_text(report)
    print(report, end='')
