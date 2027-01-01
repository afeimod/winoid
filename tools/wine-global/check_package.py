"""Verify the shipped APE, including the installed Wine layout and DX9 resources."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import zipfile

ROOT = Path(__file__).resolve().parents[2]


def check(path):
    with path.open('rb') as source:
        assert source.read(4) == b'APE2'
        size = struct.unpack('<I', source.read(4))[0]
        assert 0 < size < 4 * 1024 * 1024
        metadata = json.loads(source.read(size))
        payload_hash = hashlib.file_digest(source, 'sha256').hexdigest()
        assert payload_hash == metadata['launcher']['sha256']
        assert path.stat().st_size - size - 8 == metadata['launcher']['size']
    proton = metadata['id'] == 'winoid.proton10-arm64ec'
    manifest = json.loads((ROOT / 'tools/wine-arm64ec' / ('proton10.json' if proton else 'manifest.json')).read_text())
    assert metadata['version'] == manifest['version']
    assert metadata['launcher']['gpuTransport'] == 'direct'
    runtime = ROOT / ('build/proton10-ec' if proton else 'build/wine-ec') / 'install-arm64ec/opt/wine'
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        assert len(names) == len(set(names))
        assert sum(entry.file_size for entry in archive.infolist()) == metadata['launcher']['unpackedSize']
        missing = [str(file.relative_to(runtime)) for file in runtime.rglob('*')
                   if file.is_file() and 'wine/' + file.relative_to(runtime).as_posix() not in names]
        assert not missing, missing
        tools = json.loads(archive.read('diagnostic-tools.json'))
        for item in tools:
            actual = archive.read(item['file'])
            assert len(actual) == item['bytes']
            assert hashlib.sha256(actual).hexdigest() == item['sha256']
            assert actual == (ROOT / 'EnvMapping DX9' / item['file']).read_bytes()
        assert {'TestD3D.exe', 'CubeMap.exe', 'SphereMap.exe', 'LobbyCube.dds', 'spheremap.bmp'} <= {item['file'] for item in tools}
        for name in ['start.sh', 'launch.sh', 'audio.sh', 'dxvk.reg'] + (['proton-start.sh'] if proton else []):
            assert archive.read(name) == (ROOT / 'tools/wine-arm64ec' / name).read_bytes()
        for name in ['aarch64-windows/ntdll.dll', 'aarch64-windows/wow64.dll', 'i386-windows/ntdll.dll',
                     'aarch64-unix/ntdll.so', 'aarch64-unix/libwow64fex.so', 'aarch64-unix/winepulse.so',
                     'aarch64-windows/winepulse.drv', 'i386-windows/winepulse.drv']:
            assert archive.read('wine/lib/wine/' + name) == (runtime / 'lib/wine' / name).read_bytes()
        assert archive.read('wfm.exe') == (ROOT / 'wfm.exe').read_bytes()
        assert b'LINBOX_CAPTURE=xdamage+heartbeat' in archive.read('arm64/display')
        assert archive.read('threads.exe')[:2] == b'MZ'
        audio = json.loads(archive.read('audio/libraries.json'))
        assert {'bin/pulseaudio', 'modules/module-pipe-sink.so', 'modules/module-native-protocol-unix.so',
                'modules/module-native-protocol-tcp.so'} <= audio.keys()
        for name, digest in audio.items():
            assert hashlib.sha256(archive.read('audio/' + name)).hexdigest() == digest, name
        for name in ['wgl.exe', 'vulkan-test.exe', 'd3d9-test.exe', 'audio-test.exe', 'i386.exe', 'x64.exe', 'arm64ec.exe']:
            assert archive.read(name)[:2] == b'MZ', name
    result = dict(id=metadata['id'], version=metadata['version'], files=len(names), diagnosticFiles=len(tools),
                  completeRuntime=True, heartbeatCapture=True, payloadSha256=payload_hash, bytes=path.stat().st_size)
    print(json.dumps(result), flush=True)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('ape', type=Path)
    check(parser.parse_args().ape.resolve())
