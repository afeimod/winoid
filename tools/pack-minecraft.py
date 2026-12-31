#!/usr/bin/env python3
"""Package supplied Minecraft with a fixed ARM64 runtime; never publishes to apeshop."""
import argparse,base64,hashlib,json,os,re,shutil,struct,subprocess,tarfile,zipfile
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
os.chdir(ROOT)
BUILD=ROOT/'build/minecraft'
SOURCE=ROOT/'minecraft'
CLIENT=SOURCE/'.minecraft'
STAGE=BUILD/'stage'
GLFW_SHA='c038d34200234d071fae9345bc455e4a8f2f544ab60150765d7704e08f3dac01'
PACKAGE_VERSION='1.0.3'

def digest(path):
 h=hashlib.sha256()
 with path.open('rb') as f:
  for chunk in iter(lambda:f.read(1048576),b''):h.update(chunk)
 return h.hexdigest()
def run(*args):subprocess.run([str(x) for x in args],check=True)
def replace(path,old,new):
 s=path.read_text();assert old in s,(path,old);path.write_text(s.replace(old,new))

def glfw():
 import sys
 sys.path.insert(0,str(ROOT/'tools/minecraft'))
 from build_glfw import build
 build(STAGE/'lib/libglfw.so', STAGE/'notices')

def dialogs():
 jdk=Path('/usr/lib/jvm/java-21-openjdk-arm64')
 original=STAGE/'lib/libwinoid_tinyfd_original.so'
 if not original.exists():shutil.copyfile(STAGE/'lib/liblwjgl_tinyfd.so',original)
 # The supplied LWJGL JNI has no SONAME, so its new filename becomes DT_NEEDED.
 assert '(SONAME)' not in subprocess.check_output(['readelf','-d',original],text=True)
 run('gcc','-O2','-Wall','-Wextra','-shared','-fPIC','-I'+str(jdk/'include'),'-I'+str(jdk/'include/linux'),
     ROOT/'examples/ape/minecraft/dialogs.c','-Wl,--no-as-needed','-L'+str(STAGE/'lib'),'-l:'+original.name,
     '-o',STAGE/'lib/liblwjgl_tinyfd.so')
 (STAGE/'lib/winoid-dialogs.so').unlink(missing_ok=True)
 # Keep LWJGL's native integrity metadata accurate for this modified JNI.
 shim=(STAGE/'lib/liblwjgl_tinyfd.so').read_bytes()
 hashname='META-INF/linux/arm64/org/lwjgl/tinyfd/liblwjgl_tinyfd.so.sha1'
 native='linux/arm64/org/lwjgl/tinyfd/'
 for name in ['lwjgl-tinyfd-3.3.3.jar','lwjgl-tinyfd-natives-linux-arm64.jar']:
  jar=STAGE/'client/libraries'/name;temp=jar.with_suffix('.tmp')
  with zipfile.ZipFile(jar) as old,zipfile.ZipFile(temp,'w',zipfile.ZIP_DEFLATED) as new:
   assert hashname in old.namelist()
   for info in old.infolist():
    data=old.read(info.filename)
    if info.filename==hashname:data=hashlib.sha1(shim).hexdigest().encode()
    elif info.filename==native+'liblwjgl_tinyfd.so':data=shim
    elif info.filename==native+original.name:continue
    new.writestr(info,data)
   if 'natives-' in name:new.writestr(native+original.name,original.read_bytes())
  temp.replace(jar)

def stage():
 if STAGE.exists():shutil.rmtree(STAGE)
 (STAGE/'lib').mkdir(parents=True)
 glfw()
 jdk=Path('/usr/lib/jvm/java-21-openjdk-arm64')
 run(jdk/'bin/jlink','--module-path',jdk/'jmods','--add-modules','ALL-MODULE-PATH','--strip-debug','--no-man-pages','--no-header-files','--output',STAGE/'java')
 shutil.copytree('/usr/lib/locale/C.utf8',STAGE/'locale/C.utf8')
 run('gcc','-O2','-Wall',ROOT/'examples/ape/minecraft/launcher.c','-o',STAGE/'launcher')
 client=STAGE/'client';client.mkdir()
 for name in ['assets','versions','mods','config','resourcepacks','shaderpacks','saves']:
  if (CLIENT/name).exists():shutil.copytree(CLIENT/name,client/name)
 for name in ['options.txt','servers.dat','servers.dat_old']:
  if (CLIENT/name).is_file():shutil.copyfile(CLIENT/name,client/name)
 vanilla=json.loads((CLIENT/'versions/1.21.11/1.21.11.json').read_text())
 fabric=json.loads((CLIENT/'versions/fabric-loader-0.18.4-1.21.11/fabric-loader-0.18.4-1.21.11.json').read_text())
 libraries=client/'libraries';libraries.mkdir()
 cp=[];native=[]
 for lib in vanilla['libraries']+fabric['libraries']:
  parts=lib['name'].split(':');group,name,version=parts[:3]
  if group=='org.lwjgl':
   if len(parts)>3:continue
   path=CLIENT/'libraries/org'/name/(name+'.jar')
   native.append(CLIENT/'libraries/org'/name/(name+'-natives-linux-arm64.jar'))
  else:
   if len(parts)>3 and parts[3] not in ('linux-aarch_64',):continue
   path=CLIENT/'libraries'/Path(*group.split('.'))/name/version/(name+'-'+version+('-'+parts[3] if len(parts)>3 else '')+'.jar')
  if not path.is_file():raise SystemExit('Missing supplied dependency '+str(path))
  dest=libraries/(name+'-'+version+('-'+parts[3] if len(parts)>3 else '')+'.jar')
  shutil.copyfile(path,dest);cp.append(str(dest.relative_to(STAGE)))
 for jar in native:
  if not jar.is_file():raise SystemExit('Missing ARM64 natives '+str(jar))
  with zipfile.ZipFile(jar) as z:
   for name in z.namelist():
    if name.endswith('.so') and Path(name).name!='libglfw.so':(STAGE/'lib'/Path(name).name).write_bytes(z.read(name))
  shutil.copyfile(jar,libraries/jar.name)
 dialogs()
 cp.append('client/versions/1.21.11/1.21.11.jar')
 shutil.copyfile(STAGE/'lib/libopenal.so',STAGE/'lib/libopenal.so.1')
 run('gcc','-O2','-Wall','-shared','-fPIC',ROOT/'examples/ape/minecraft/cpu.c',ROOT/'examples/ape/minecraft/audio.c',
     '-Wl,--no-as-needed','-L'+str(STAGE/'lib'),'-l:libopenal.so.1','-ldl','-pthread','-o',STAGE/'lib/winoid-cpu.so')
 (STAGE/'launch.json').write_text(json.dumps(dict(mainClass=fabric['mainClass'],classpath=cp,version=vanilla['id'],assets=vanilla['assetIndex']['id']),indent=2)+'\n')
 extras=STAGE/'extras/server';extras.mkdir(parents=True)
 for name in ['server.jar','libraries','mods','world','versions','eula.txt','server.properties']:
  origin=SOURCE/name
  if origin.is_dir():shutil.copytree(origin,extras/name)
  elif origin.is_file():shutil.copyfile(origin,extras/name)
 base=Path('/usr/lib/aarch64-linux-gnu')
 with zipfile.ZipFile(ROOT/'app/src/main/assets/arm64-linux/glibc.zip') as z:supplied={Path(n).name for n in z.namelist()}
 pending=['libEGL.so.1','libEGL_mesa.so.0','libGL.so.1','libGLX_mesa.so.0','swrast_dri.so','libnss_dns.so.2','libnss_files.so.2','libflite_cmu_us_kal16.so.1']
 origins={}
 def needed(path):
  r=subprocess.run(['readelf','-d',str(path)],capture_output=True,text=True)
  return re.findall(r'\(NEEDED\).*?\[(.*?)\]',r.stdout)
 for f in STAGE.rglob('*'):
  if f.is_file():
   with f.open('rb') as stream:elf=stream.read(4)==b'\x7fELF'
   if elf:pending.extend(needed(f))
 while pending:
  name=pending.pop()
  if name in supplied or name in origins or (STAGE/'lib'/name).exists():continue
  origin=next((p/name for p in [base,base/'dri',jdk/'lib',jdk/'lib/server'] if (p/name).is_file()),None)
  if origin is None:raise SystemExit('Missing ELF dependency '+name)
  origins[name]=origin.resolve();shutil.copyfile(origin,STAGE/'lib'/name);pending.extend(needed(origin))
 for name,path in origins.items():
  if 'AArch64' not in subprocess.check_output(['readelf','-h',path],text=True):raise SystemExit('Not ARM64: '+name)
 shutil.copyfile(STAGE/'lib/libflite_cmu_us_kal16.so.1',STAGE/'lib/libflite_cmu_us_kal16.so')
 packages=set()
 for path in origins.values():
  result=subprocess.run(['dpkg-query','-S',str(path)],capture_output=True,text=True)
  for line in result.stdout.splitlines():packages.add(line.split(':')[0])
 for name in packages:
  notice=Path('/usr/share/doc')/name/'copyright'
  if notice.is_file():shutil.copyfile(notice,STAGE/'notices'/(name+'.txt'))
 (STAGE/'egl.json').write_text(json.dumps({'file_format_version':'1.0.0','ICD':{'library_path':'libEGL_mesa.so.0'}}))
 (STAGE/'notices/dependencies.json').write_text(json.dumps({k:str(v) for k,v in origins.items()},indent=2)+'\n')
 for doc in Path('/usr/share/common-licenses').iterdir():
  if doc.is_file():shutil.copyfile(doc,STAGE/'notices'/doc.name)
 for name in ['openjdk-21-jre-headless','openjdk-21-jre','libgl1-mesa-dri','libegl-mesa0','libllvm20','libllvm21']:
  p=Path('/usr/share/doc')/name/'copyright'
  if p.is_file():shutil.copyfile(p,STAGE/'notices'/(name+'.txt'))
 for f in (ROOT/'examples/ape/minecraft').iterdir():
  if f.is_file():shutil.copyfile(f,STAGE/'notices'/f.name)
 print('Staged Minecraft runtime',flush=True)

def package():
 # Graphics now belong to the shared Linux image shipped in Winoid 0.7.11.
 # Remove only byte-identical libraries; keep the game's OpenAL preload shim.
 graphics=ROOT/'build/linux-arm64/graphics-stage/opt/winoid/graphics/lib'
 image=json.loads((ROOT/'app/src/main/assets/linux-arm64/runtime.json').read_text())
 assert graphics.is_dir(), 'Prepare the shared Linux image before packaging Minecraft'
 removed=[]
 for library in graphics.iterdir():
  local=STAGE/'lib'/library.name
  if library.is_file() and local.is_file() and digest(library)==digest(local):
   local.unlink();removed.append(library.name)
 (STAGE/'notices/shared-linux-runtime.json').write_text(json.dumps(dict(
  minimumHostVersion='0.7.11',linuxImageId=image['imageId'],
  graphicsDirectory=image['graphicsDirectory'],sharedLibraries=sorted(
   library.name for library in graphics.iterdir() if library.is_file() and not (STAGE/'lib'/library.name).exists())),indent=2)+'\n')
 print('Using shared Linux graphics; removed duplicate libraries:',len(removed),flush=True)
 for f in (ROOT/'examples/ape/minecraft').iterdir():
  if f.is_file():shutil.copyfile(f,STAGE/'notices'/f.name)
 archive=BUILD/'minecraft.zip'
 with zipfile.ZipFile(archive,'w',zipfile.ZIP_DEFLATED,compresslevel=4) as out:
  for f in sorted(STAGE.rglob('*')):
   if not f.is_file():continue
   info=zipfile.ZipInfo(f.relative_to(STAGE).as_posix(),(2000,1,1,0,0,0));info.external_attr=0o100600<<16;info.compress_type=zipfile.ZIP_DEFLATED
   with f.open('rb') as src,out.open(info,'w',force_zip64=True) as dest:shutil.copyfileobj(src,dest,1048576)
 icon='data:image/png;base64,'+base64.b64encode((SOURCE/'mclogo.png').read_bytes()).decode()
 meta=dict(id='winoid.minecraft',name='Minecraft',version=PACKAGE_VERSION,description='Minecraft Java 1.21.11 · Fabric · Linux ARM64。配套 Winoid 0.7.11：共用 Linux 运行环境、Mesa 和 Android GLES 服务，移除重复图形库；保留模组、资源与存档。',icon=icon)
 header=dict(meta,format='ape/2',html='<p>请更新到支持 Minecraft 的配套 Winoid 后启动。</p>',blocks=[dict(name='minecraft.zip',size=archive.stat().st_size)])
 raw=json.dumps(header,ensure_ascii=False,separators=(',',':')).encode()
 ape=BUILD/('Minecraft-1.21.11-'+PACKAGE_VERSION+'.ape')
 with ape.open('wb') as dest,archive.open('rb') as src:dest.write(b'APE2'+struct.pack('<I',len(raw))+raw);shutil.copyfileobj(src,dest,1048576)
 pin=dict(sha256=digest(archive),size=archive.stat().st_size,unpackedSize=sum(f.stat().st_size for f in STAGE.rglob('*') if f.is_file()))
 (ROOT/'app/src/main/assets/minecraft-runtime.json').write_text(json.dumps(pin,indent=2)+'\n')
 (BUILD/'Minecraft-上架元数据.json').write_text(json.dumps(dict(meta,size=ape.stat().st_size,sha256=digest(ape)),ensure_ascii=False,indent=2)+'\n')
 print(ape,ape.stat().st_size,digest(ape),flush=True)

if __name__=='__main__':
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('--stage-only',action='store_true');p.add_argument('--reuse-stage',action='store_true');args=p.parse_args()
 BUILD.mkdir(parents=True,exist_ok=True)
 if not args.reuse_stage:stage()
 if not args.stage_only:package()
