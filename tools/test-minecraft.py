#!/usr/bin/env python3
"""Launch the exact staged ARM64 runtime, capture frames and exercise input."""
import json,os,selectors,shutil,struct,subprocess,time,zlib,threading
from pathlib import Path
from minecraft.renderer_config import environment as renderer_environment, graphics_directory, library_directories
from minecraft.runtime_config import prepare as prepare_runtime
ROOT=Path(__file__).resolve().parents[1]
BASE=ROOT/'build/minecraft'
GAME=Path(os.environ.get('MC_GAME',BASE/'stage'))
RUNTIME=prepare_runtime(BASE)
PROFILE=Path(os.environ.get('MC_PROFILE',BASE/'test-profile'))
WIDTH=int(os.environ.get('MC_WIDTH','960'));HEIGHT=int(os.environ.get('MC_HEIGHT','540'))
loader=RUNTIME/'lib/ld-linux-aarch64.so.1'
PROFILE.mkdir(exist_ok=True)
for name in ['options.txt','mods','config','saves']:
 target=PROFILE/name
 if not target.exists():
  src=GAME/'client'/name
  if src.is_dir():shutil.copytree(src,target)
  elif src.exists():shutil.copyfile(src,target)
options=PROFILE/'options.txt'
display={'overrideWidth':'0','overrideHeight':'0','fullscreen':'false','guiScale':'0'}
lines=[s for s in options.read_text().splitlines() if s.split(':',1)[0] not in display] if options.exists() else []
options.write_text('\n'.join(lines+[k+':'+v for k,v in display.items()])+'\n')
data=json.loads((GAME/'launch.json').read_text())
cp=':'.join(str(GAME/p) for p in data['classpath'])
mode=os.environ.get('MC_RENDERER','software')
lib=':'.join(str(p) for p in [*library_directories(mode),RUNTIME/'lib',GAME/'lib',GAME/'java/lib',GAME/'java/lib/server'])
fixture_icd=os.environ.get('MC_TEST_VULKAN_ICD')
if fixture_icd:
 assert mode=='zink', 'Fixture Vulkan is only supported for explicit direct Zink tests'
 lib+=':/usr/lib/aarch64-linux-gnu'
args=[str(loader),'--inhibit-cache','--library-path',lib,str(GAME/'launcher'),str(loader),'--inhibit-cache','--library-path',lib,'--preload',str(GAME/'lib/winoid-cpu.so'),str(GAME/'java/bin/java'),
 '-Xms256M','-Xmx1536M','-XX:ActiveProcessorCount=4','-XX:+UseG1GC','-XX:-UsePerfData','-Djava.awt.headless=true',
 '-Dwindow.width='+str(WIDTH),'-Dwindow.height='+str(HEIGHT),
 '-Dorg.lwjgl.librarypath='+str(GAME/'lib'),'-Dorg.lwjgl.glfw.libname='+str(Path(os.environ.get('MC_GLFW',graphics_directory()/'minecraft/libglfw.so'))),
 '-Dorg.lwjgl.opengl.libname='+str(graphics_directory()/'lib/libGL.so.1'),
 '-Dorg.lwjgl.openal.libname='+str(GAME/'lib/winoid-cpu.so'),
 '-Djava.library.path='+str(GAME/'lib'),'-Duser.home='+str(PROFILE),'-Djava.io.tmpdir='+str(PROFILE),
 '-cp',cp,data['mainClass'],'--version','1.21.11','--gameDir',str(PROFILE),'--assetsDir',str(GAME/'client/assets'),'--assetIndex',data['assets'],
 '--username','Player','--uuid','a01e3843e5213998958af459800e4d11','--accessToken','0','--userType','msa','--versionType','release','--width',str(WIDTH),'--height',str(HEIGHT)]
if os.environ.get('MC_PROBE'):args.insert(args.index('-Xms256M'),'-javaagent:'+str(BASE/'probe.jar'))
env=dict(HOME=str(PROFILE),TMPDIR=str(PROFILE),LANG='C.UTF-8',PATH='/usr/bin:/bin',
 GCONV_PATH=str(RUNTIME/'lib/gconv'),LOCPATH=str(GAME/'locale'),WINOID_INPUT_TRACE='1',WINOID_WIDTH=str(WIDTH),WINOID_HEIGHT=str(HEIGHT))
cache=PROFILE/'cache';cache.mkdir(exist_ok=True)
env.update(renderer_environment(mode,GAME,cache))
if fixture_icd:
 env.update(VK_ICD_FILENAMES=fixture_icd,VK_DRIVER_FILES=fixture_icd,LIBGL_ALWAYS_SOFTWARE='1',NODEVICE_SELECT='1')
(BASE/'test-renderer-environment.json').write_text(json.dumps(env,indent=2))
(BASE/'test-command.json').write_text(json.dumps(args,indent=2))
log=(BASE/'test.log').open('w')
child=subprocess.Popen(args,cwd=PROFILE,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=log)
selector=selectors.DefaultSelector();selector.register(child.stdout,selectors.EVENT_READ)
buf=bytearray();frames=0;audio=0;locked=False;worldFrames=0;started=time.monotonic();sent=False;last=None;resized=False;nativeResized=False;worldTimes={};menuTimes=[]
captureMetrics=[]
def png(path,rgba,width=None,height=None):
 width=width or WIDTH;height=height or HEIGHT
 def chunk(tag,data):return struct.pack('>I',len(data))+tag+data+struct.pack('>I',zlib.crc32(tag+data))
 raw=b''.join(b'\0'+rgba[i:i+width*4] for i in range(0,len(rgba),width*4))
 path.write_bytes(b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',width,height,8,6,0,0,0))+chunk(b'IDAT',zlib.compress(raw))+chunk(b'IEND',b''))
try:
 while time.monotonic()-started<int(os.environ.get('MC_TIMEOUT','600')):
  if not selector.select(1):
   if child.poll() is not None:break
   continue
  block=os.read(child.stdout.fileno(),262144)
  if not block:break
  buf.extend(block)
  while len(buf)>=12:
   w,h,size=struct.unpack_from('<III',buf)
   assert 640<=w<=2560 and 360<=h<=1600 and size==w*h*4 or w==0 and (h==2 and size==4 or h==3 and size in (32,44,48) or h==44100 and size<=65536),(w,h,size,buf[:100])
   if len(buf)<12+size:break
   if w==0:
    if h==3:captureMetrics.append(struct.unpack_from('<'+str(size//4)+'I',buf,12))
    elif h==44100:audio+=1
    else:locked=bool(struct.unpack_from('<I',buf,12)[0])
    del buf[:12+size];continue
   WIDTH=w;HEIGHT=h;last=bytes(buf[12:12+size]);del buf[:12+size];frames+=1
   if 160<=frames<350:menuTimes.append(time.monotonic())
   if locked:
    worldTimes.setdefault(str(w)+'x'+str(h),[]).append(time.monotonic())
    worldFrames+=1
    if worldFrames==1:child.stdin.write(struct.pack('<iii',6,87,0)+struct.pack('<iii',1,18,4));child.stdin.flush()
    if worldFrames==30:child.stdin.write(struct.pack('<iii',7,87,0));child.stdin.flush()
    if worldFrames==35:child.stdin.write(struct.pack('<iii',12,1920,1080));child.stdin.flush()
    if w==1920 and h==1080:nativeResized=True
    if nativeResized and worldFrames>=45 and not resized:child.stdin.write(struct.pack('<iii',12,800,450));child.stdin.flush()
    if w==800 and h==450:resized=True
   if frames%30==0:
    png(BASE/'test-latest.png',last)
    print('frames',frames,'elapsed',round(time.monotonic()-started,1),flush=True)
   if frames==150 and not sent:
    child.stdin.write(struct.pack('<iii',6,256,0)+struct.pack('<iii',7,256,0));child.stdin.flush();sent=True
   if frames==360:
    child.stdin.write(struct.pack('<iii',1,WIDTH//2,HEIGHT//2-4)+struct.pack('<iii',2,0,0)+struct.pack('<iii',3,0,0));child.stdin.flush()
   if frames==420:
    png(BASE/'test-world-list.png',last)
    child.stdin.write(struct.pack('<iii',1,WIDTH//2,130)+struct.pack('<iii',2,0,0)+struct.pack('<iii',3,0,0));child.stdin.flush()
   if frames==450:
    scale=max(1,min(WIDTH//320,HEIGHT//240))
    child.stdin.write(struct.pack('<iii',1,WIDTH//2-75*scale,HEIGHT-42*scale)+struct.pack('<iii',2,0,0)+struct.pack('<iii',3,0,0));child.stdin.flush()
   if frames>=700 and worldFrames>=60:break
  if frames>=700 and worldFrames>=60:break
 result=dict(width=WIDTH,height=HEIGHT,frames=frames,audioPackets=audio,worldFrames=worldFrames,locked=locked,elapsed=round(time.monotonic()-started,1),exitCode=child.poll(),inputSent=sent,resizePassed=resized,nativeResizePassed=nativeResized)
 def rate(times):return round((len(times)-1)/(times[-1]-times[0]),2) if len(times)>1 and times[-1]>times[0] else 0
 result.update(menuFps=rate(menuTimes),worldFpsByResolution={key:rate(times) for key,times in worldTimes.items()},captureMetrics=captureMetrics)
 if last:png(BASE/'test-latest.png',last)
 (BASE/'test-result.json').write_text(json.dumps(result,indent=2)+'\n');print(json.dumps(result),flush=True)
 assert frames>=700 and child.poll() is None and audio>0 and worldFrames>=60 and resized and nativeResized,result
finally:
 def drain():
  while child.stdout.read(262144):pass
 threading.Thread(target=drain,daemon=True).start()
 if child.poll() is None:
  try:child.stdin.write(struct.pack('<iii',0,0,0));child.stdin.flush()
  except BrokenPipeError:pass
 try:child.wait(20)
 except subprocess.TimeoutExpired:child.terminate();child.wait(10)
 log.close()
