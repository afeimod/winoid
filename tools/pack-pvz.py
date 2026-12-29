#!/usr/bin/env python3
"""Build the fixed ARM64 Linux edition from a local, supplied game and its runtime."""
import argparse, base64, hashlib, json, os, re, shutil, struct, subprocess, zipfile
from pathlib import Path

os.chdir(Path(__file__).resolve().parents[1])
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--reuse-archive', action='store_true', help='Reuse the existing pinned build/pvz.zip without changing game data')
args = parser.parse_args()

def digest(path):
    checksum = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1048576), b''): checksum.update(block)
    return checksum.hexdigest()

source = Path('pvz/game')
root = Path('build/pvz-stage')
lib = root/'lib'
system = Path('/usr/lib/aarch64-linux-gnu')
loader = 'ld-linux-aarch64.so.1'
def needed(path):
    info = subprocess.check_output(['readelf','-d',path],env={'LC_ALL':'C'},text=True)
    return re.findall(r'\(NEEDED\).*?\[(.*?)\]', info)

archive = Path('build/pvz.zip')
if args.reuse_archive:
    expected, size = Path('app/src/main/assets/pvz.sha256').read_text().split()
    if archive.stat().st_size != int(size) or digest(archive) != expected:
        raise SystemExit('Existing archive does not match the pinned game data')
else:
    if 'AArch64' not in subprocess.check_output(['readelf','-h',source/'pvz-portable'],env={'LC_ALL':'C'},text=True):
        raise SystemExit('Expected an aarch64 executable')
    if root.exists(): shutil.rmtree(root)
    lib.mkdir(parents=True)
    for name in ['pvz-portable','main.pak']:
        shutil.copyfile(source/name,root/name)
    shutil.copytree(source/'properties',root/'properties')
    for module in ['UTF-16.so','gconv-modules']:
        shutil.copyfile(system/'gconv'/module,lib/module)
    shutil.copyfile(system/loader, root/loader)
    (root/loader).chmod(0o700)
    (root/'egl.json').write_text(json.dumps({'file_format_version':'1.0.0','ICD':{'library_path':'libEGL_mesa.so.0'}}))
    subprocess.run(['gcc','-O2','-Wall','-shared','-fPIC','examples/ape/pvz/display.c','-o',lib/'display.so','-ldl','-pthread'],check=True)
    pending = needed(root/'pvz-portable') + needed(lib/'display.so') + ['libEGL.so.1','libGLESv2.so.2','libEGL_mesa.so.0','swrast_dri.so']
    origins = {loader:(system/loader).resolve()}
    while pending:
        name = pending.pop()
        if name in origins: continue
        path = next((base/name for base in [source/'lib',system,system/'dri'] if (base/name).is_file()),None)
        if not path: raise SystemExit('Missing '+name)
        origins[name] = path.resolve()
        shutil.copyfile(path,lib/name)
        pending.extend(needed(path))
    notices = root/'notices'
    notices.mkdir()
    paths = [str(path) for path in origins.values() if path.is_relative_to(system)]
    packages = subprocess.run(['dpkg-query','-S',*paths],text=True,capture_output=True,check=True).stdout
    for line in packages.splitlines():
        package = line.split(':')[0]
        shutil.copyfile(Path('/usr/share/doc')/package/'copyright', notices/(package+'.txt'))
    for license in Path('/usr/share/common-licenses').iterdir():
        if not license.is_symlink(): shutil.copyfile(license,notices/license.name)
    shutil.copyfile('examples/ape/pvz/display.c',notices/'display.c')
    print('Staged',len(origins),'libraries',flush=True)
    with zipfile.ZipFile(archive,'w',compression=zipfile.ZIP_DEFLATED,compresslevel=4) as out:
        for path in sorted(root.rglob('*')):
            if path.is_file():
                os.utime(path,(946684800,946684800))
                out.write(path,path.relative_to(root))
subprocess.run(['ffmpeg','-y','-loglevel','error','-i','pvz/pvz.png','-vf','scale=96:96','-frames:v','1','build/pvz.png'],check=True)
icon = 'data:image/png;base64,'+base64.b64encode(Path('build/pvz.png').read_bytes()).decode()
meta = dict(id='winoid.pvz',name='植物大战僵尸',version='1.1.0',icon=icon,
            description='ARM64 版 · 需 Winoid 0.7.2。Android 原生 GPU 加速、CPU 兼容、1–3 倍速。建议预留 1.5 GB。')
header = dict(meta,format='ape/2',html='<p>请在 ARM64 设备上使用 Winoid 0.7.2 打开此游戏。</p>',
              blocks=[dict(name='pvz.zip',size=archive.stat().st_size)])
raw = json.dumps(header,ensure_ascii=False,separators=(',',':')).encode()
ape = Path('build/植物大战僵尸.ape')
with ape.open('wb') as out, archive.open('rb') as src:
    out.write(b'APE2'+struct.pack('<I',len(raw))+raw)
    shutil.copyfileobj(src,out)

Path('app/src/main/assets/pvz.sha256').write_text(digest(archive)+' '+str(archive.stat().st_size)+'\n')
link = dict(meta,size=ape.stat().st_size,sha256=digest(ape),shareUrl='https://example.com/replace-with-share',shareCode='1234')
Path('build/植物大战僵尸上架模板.link.json').write_text(json.dumps(link,ensure_ascii=False,indent=2)+'\n')
folder = Path('apeshop/games')
folder.mkdir(exist_ok=True)
for old in folder.glob(ape.name+'.*'):
    if old.suffix[1:].isdigit(): old.unlink()
with ape.open('rb') as src:
    i = 0
    while chunk := src.read(32*1024*1024):
        (folder/(ape.name+('.'+str(i) if i else ''))).write_bytes(chunk)
        i += 1
subprocess.run(['node','tools/index-ape.mjs'],check=True)
print(ape,link['size'],link['sha256'])
