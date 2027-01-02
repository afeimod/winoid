#!/usr/bin/env python3
"""Check the final APK assets, sign with the existing local upgrade key and verify."""
import argparse
import hashlib
import json
import shutil
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def digest(path):
    result = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1048576), b''):
            result.update(block)
    return result.hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--signer', required=True)
    parser.add_argument('--version', default='0.7.15')
    parser.add_argument('--version-code', type=int, default=52)
    parser.add_argument('--reference', type=Path, default=ROOT / 'artifacts/Winoid-0.7.14.apk')
    parser.add_argument('--output-dir', type=Path, default=ROOT / 'build/linux-arm64')
    parser.add_argument('--keystore', type=Path, default=Path.home() / '.android/debug.keystore')
    args = parser.parse_args()
    base = args.output_dir
    base.mkdir(parents=True, exist_ok=True)
    unsigned = ROOT / 'app/build/outputs/apk/release/app-release-unsigned.apk'
    metadata = json.loads((unsigned.parent / 'output-metadata.json').read_text())
    assert metadata['applicationId'] == 'com.winoid'
    assert all(e['versionName'] == args.version and e['versionCode'] == args.version_code for e in metadata['elements'])
    badging = subprocess.check_output(['aapt', 'dump', 'badging', str(unsigned)], text=True)
    package = next(line for line in badging.splitlines() if line.startswith('package: '))
    assert "name='com.winoid'" in package
    assert ("versionName='" + args.version + "'") in package
    assert ("versionCode='" + str(args.version_code) + "'") in package
    assert "sdkVersion:'26'" in badging.splitlines()
    subprocess.run(['python3', str(ROOT / 'tools/runtime/verify_android_zstd.py'), str(unsigned),
                    '--output', str(base / 'android-zstd-verification.json')], check=True)
    assets = ROOT / 'app/src/main/assets'
    with zipfile.ZipFile(unsigned) as archive:
        for name in ['minecraft-runtime.json', 'minecraft-renderers.json', 'linux-arm64/runtime.json',
                     'linux-arm64/ubuntu-base.tar.zst', 'linux-arm64/graphics.tar.zst',
                     'arm64-linux/glibc.zip', 'arm64-linux/support.zip']:
            assert hashlib.sha256(archive.read('assets/' + name)).hexdigest() == digest(assets / name), name
        for name in ['ape.js', 'ape.css', 'ape-pvz.js', 'ape-minecraft.js', 'ape-linux.js', 'arm64-runtime.js', 'shell.js', 'index.html']:
            assert archive.read('assets/www/' + name) == (assets / 'www' / name).read_bytes(), name
        native = {'minecraft-native': ['libwinoid_linux_gpu.so', 'libepoxy.so', 'libvirglrenderer.so', 'libvirgl_test_server.so', 'libwinoid_zink.so',
                                      'libwinoid_vulkan.so', 'libadrenotools.so', 'libhook_impl.so', 'libmain_hook.so', 'libfile_redirect_hook.so', 'libgsl_alloc_hook.so'],
                  'linux-native': ['libwinoid_proot.so', 'libwinoid_proot_loader.so', 'libwtalloc.so', 'libandroid-shmem.so'],
                  'terminal-native': ['libwinoid_arm64_runner.so', 'libwinoid_gles.so', 'libwinoid_wine_flock.so']}
        for folder, libraries in native.items():
            for name in libraries:
                assert archive.read('lib/arm64-v8a/' + name) == (ROOT / 'app/build' / folder / 'arm64-v8a' / name).read_bytes(), name
        wrapper = ROOT / 'app/build/wrapper-assets/gpu-wrapper'
        if wrapper.is_dir():
            for source in wrapper.rglob('*'):
                if source.is_file():
                    name = 'assets/gpu-wrapper/' + source.relative_to(wrapper).as_posix()
                    assert archive.read(name) == source.read_bytes(), name
        assert not any('/games/' in name for name in archive.namelist())
    aligned = base / ('Winoid-' + args.version + '-aligned.apk')
    apk = base / ('Winoid-' + args.version + '.apk')
    subprocess.run(['zipalign', '-f', '4', str(unsigned), str(aligned)], check=True)
    subprocess.run([args.signer, 'sign', '--ks', str(args.keystore), '--ks-key-alias', 'androiddebugkey',
                    '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--out', str(apk), str(aligned)], check=True)

    def verify(path):
        output = subprocess.check_output([args.signer, 'verify', '--verbose', '--print-certs', str(path)], text=True)
        certificate = next(line.split(': ', 1)[1] for line in output.splitlines()
                           if line.startswith('Signer #1 certificate SHA-256 digest:'))
        return output, certificate

    output, certificate = verify(apk)
    assert certificate == verify(args.reference)[1]
    assert 'Verified using v2 scheme (APK Signature Scheme v2): true' in output
    assert 'Verified using v3 scheme (APK Signature Scheme v3): true' in output
    subprocess.run(['zipalign', '-c', '4', str(apk)], check=True)
    (base / 'apk-signature.log').write_text(output)
    report = dict(applicationId='com.winoid', version=args.version, versionCode=args.version_code, apkSize=apk.stat().st_size,
                  apkSha256=digest(apk), certificateSha256=certificate, matchingUpgradeCertificate=True,
                  packagedManifestMatches=True, packagedAssetsMatchSource=True, packagedNativeLibrariesMatch=True,
                  signatureV2V3=True, zipAligned=True)
    (base / 'apk-verification.json').write_text(json.dumps(report, indent=2) + '\n')
    shutil.copyfile(apk, ROOT / 'artifacts' / apk.name)
    print(json.dumps(report), flush=True)


if __name__ == '__main__':
    main()
