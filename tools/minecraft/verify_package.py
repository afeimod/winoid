#!/usr/bin/env python3
"""Verify a release APE and unpack it with Android's production extractor."""
import argparse
import hashlib
import json
import shutil
import struct
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def digest(path):
    value = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1048576), b''):
            value.update(block)
    return value.hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('ape', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    payload = args.output / 'payload.zip'
    with args.ape.open('rb') as source:
        assert source.read(4) == b'APE2'
        header_size = struct.unpack('<I', source.read(4))[0]
        assert 0 < header_size < 1048576
        header = json.loads(source.read(header_size))
        assert header['id'] == 'winoid.minecraft' and header['format'] == 'ape/2'
        assert len(header['blocks']) == 1 and header['blocks'][0]['name'] == 'minecraft.zip'
        with payload.open('wb') as destination:
            shutil.copyfileobj(source, destination, 1048576)
    pin = json.loads((ROOT / 'app/src/main/assets/minecraft-runtime.json').read_text())
    assert payload.stat().st_size == pin['size'] == header['blocks'][0]['size']
    assert digest(payload) == pin['sha256']
    with zipfile.ZipFile(payload) as archive:
        files = archive.infolist()
        assert sum(info.file_size for info in files) == pin['unpackedSize']
        shared = json.loads(archive.read('notices/shared-linux-runtime.json'))
        image = json.loads((ROOT / 'app/src/main/assets/linux-arm64/runtime.json').read_text())
        assert shared['linuxImageId'] == image['imageId']
        assert 'libGL.so.1' in shared['sharedLibraries']
        assert all('lib/' + name not in archive.namelist() for name in shared['sharedLibraries'])
    classes = args.output / 'classes'
    classes.mkdir(exist_ok=True)
    java = classes / 'VerifyMinecraftPackage.java'
    java.write_text('package com.winoid.desktop; import java.io.File; public final class VerifyMinecraftPackage { public static void main(String[] a) { MinecraftPackage.INSTANCE.extract(new File(a[0]), new File(a[1]), a[2], Long.parseLong(a[3]), Long.parseLong(a[4])); System.out.println("PRODUCTION_MINECRAFT_EXTRACTOR_PASSED"); }}')
    cache = Path('/root/.gradle/caches/modules-2/files-2.1')
    kotlin = next((cache / 'org.jetbrains.kotlin/kotlin-stdlib/2.2.21').rglob('*.jar'))
    classpath = str(ROOT / 'app/build/tmp/kotlin-classes/release') + ':' + str(kotlin)
    subprocess.run(['javac', '-cp', classpath, '-d', str(classes), str(java)], check=True)
    game = args.output / 'game'
    subprocess.run(['java', '-cp', classpath + ':' + str(classes), 'com.winoid.desktop.VerifyMinecraftPackage',
                    str(payload), str(game), pin['sha256'], str(pin['size']), str(pin['unpackedSize'])], check=True)
    report = dict(version=header['version'], apeSize=args.ape.stat().st_size, apeSha256=digest(args.ape),
                  payloadSha256=pin['sha256'], unpackedSize=pin['unpackedSize'], verifiedFiles=len(files),
                  productionExtractor=True, sharedLinuxImage=image['imageId'], sharedLibraries=shared['sharedLibraries'])
    (args.output / 'verification.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report), flush=True)


if __name__ == '__main__':
    main()
