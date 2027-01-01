"""Bundle complete user-provided DX9 examples for both Wine and Proton."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil

ROOT = Path(__file__).resolve().parents[2]


def stage(app):
    source = ROOT / 'EnvMapping DX9'
    required = ['TestD3D.exe', 'CubeMap.exe', 'SphereMap.exe', 'd3dx9_30.dll',
                'D3DX9ab.dll', 'D3DX9sab.dll', 'DXErr9ab.dll', 'LobbyCube.dds', 'spheremap.bmp']
    for name in required:
        if not (source / name).is_file():
            raise FileNotFoundError(source / name)
    files = []
    for path in sorted(source.iterdir()):
        if path.is_file():
            target = app / path.name
            if target.exists():
                target.unlink()  # Staging can use hardlinks; never overwrite a shared inode.
            shutil.copyfile(path, target)
            files.append(dict(file=path.name, bytes=path.stat().st_size,
                              sha256=hashlib.sha256(path.read_bytes()).hexdigest()))
    (app / 'diagnostic-tools.json').write_text(json.dumps(files, indent=2) + '\n')
    (app / '使用说明.txt').write_text(
        '默认启动 WFM。测试工具及其纹理位于 Z:\\app，也可通过 C:\\Winoid-Tools 访问。\n'
        'TestD3D.exe 为 DX9 动画测试；CubeMap.exe、SphereMap.exe 的资源需与程序放在一起。\n'
        'D: 软链接到手机 Download，E: 软链接到 exagear；清理前缀只删除链接。\n'
        '在 Wine 全局配置选择 DXVK（Vulkan）或 WineD3D（OpenGL），停止后重新启动生效。\n', encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('app', type=Path)
    stage(parser.parse_args().app)
