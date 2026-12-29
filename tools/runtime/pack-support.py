#!/usr/bin/env python3
"""Bundle the supplied game's reusable ARM64 dependencies and the SDL frontend.
Run in the ARM64 build environment after tools/pack-arm64-runtime.py.
Does not repackage game assets or change the pinned APE.
"""
import hashlib,json,re,shutil,subprocess,zipfile
from pathlib import Path
ROOT=Path(__file__).resolve().parents[2]
assets=ROOT/'app/src/main/assets/arm64-linux'
stage=ROOT/'build/pvz-stage/lib'
base=Path('/usr/lib/aarch64-linux-gnu')
shared=ROOT/'build/arm64-support'
if shared.exists():shutil.rmtree(shared)
(shared/'lib').mkdir(parents=True)
(shared/'bin').mkdir()
subprocess.run(['gcc','-O2','-Wall','-shared','-fPIC',str(ROOT/'examples/ape/pvz/display.c'),'-o',str(shared/'lib/winoid-sdl.so'),'-ldl','-pthread'],check=True)
shutil.copyfile('/bin/dash',shared/'bin/sh')
with zipfile.ZipFile(assets/'glibc.zip') as z:existing={Path(p).name for p in z.namelist()}
needed=['libSDL2-2.0.so.0','libstdc++.so.6','libgcc_s.so.1','libpng16.so.16','libjpeg.so.62','libopenmpt.so.0','libmpg123.so.0','libvorbisfile.so.3','libvorbis.so.0','libogg.so.0','libz.so.1']
origins={}
while needed:
 name=needed.pop()
 if name in existing or name in origins:continue
 src=next((p/name for p in [stage,base] if (p/name).is_file()),None)
 if not src:raise SystemExit('Missing dependency '+name)
 origins[name]=src
 shutil.copyfile(src,shared/'lib'/name)
 info=subprocess.check_output(['readelf','-d',src],text=True)
 needed.extend(re.findall(r'\(NEEDED\).*?\[(.*?)\]',info))
notices=shared/'notices';notices.mkdir()
for name in ['dash','libsdl2-2.0-0','libstdc++6','libgcc-s1','libpng16-16t64','libjpeg-turbo8','libopenmpt0t64','libmpg123-0t64','libvorbisfile3','libvorbis0a','libogg0','zlib1g','libicu74']:
 src=Path('/usr/share/doc')/name/'copyright'
 if src.is_file():shutil.copyfile(src,notices/(name+'.txt'))
for name in ['GPL-2','GPL-3','LGPL-2.1','LGPL-3','BSD']:shutil.copyfile('/usr/share/common-licenses/'+name,notices/name)
for src in [ROOT/'examples/ape/pvz/display.c',ROOT/'examples/ape/pvz/gles-client.h',ROOT/'examples/ape/pvz/gles-client.inc',ROOT/'app/src/main/cpp/gles/wire-common.h',ROOT/'app/src/main/cpp/gles/opcodes.h']:shutil.copyfile(src,notices/src.name)
with zipfile.ZipFile(assets/'support.zip','w') as z:
 for path in sorted(shared.rglob('*')):
  if path.is_file():z.writestr(zipfile.ZipInfo(path.relative_to(shared).as_posix()),path.read_bytes(),zipfile.ZIP_DEFLATED,6)
(assets/'support.sha256').write_text(hashlib.sha256((assets/'support.zip').read_bytes()).hexdigest()+'\n')
print('Shared dependencies',len(origins),'compressed bytes',(assets/'support.zip').stat().st_size)
