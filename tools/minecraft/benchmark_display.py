#!/usr/bin/env python3
"""Compare capture/transport costs on software fixtures, or direct device Mesa.

The workload clears two half screens and checks GL state each swap. It is a
pipeline microbenchmark, not a Minecraft FPS or Android display benchmark.
Run test_display.py once to build the probe. System/custom Bionic drivers must
be measured on Android using the launcher diagnostics; these host fixtures
cannot measure their hardware performance.
"""
import argparse
import ctypes
import json
import mmap
import os
from pathlib import Path
import resource
import signal
import struct
import subprocess
import tempfile
import time
from renderer_config import environment, library_directories
from runtime_config import prepare

ROOT=Path(__file__).resolve().parents[2]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--backends',nargs='+',choices=['software','gles-system','zink-system','android','android-compat','zink'],default=['software','gles-system','zink-system'])
parser.add_argument('--thread-sync',nargs='+',choices=['0','1'],default=['0','1'])
parser.add_argument('--readback',nargs='+',choices=['sync','async','force-pbo'],default=['async'])
parser.add_argument('--seconds',type=float,default=4)
parser.add_argument('--repeat',type=int,default=3)
parser.add_argument('--capture-fps',type=int,default=60)
parser.add_argument('--queue-depth',choices=['0','3'],default='3',help='0 reproduces the old unbounded GPU queue; diagnostic only')
parser.add_argument('--glfw',type=Path,help='Compare a separate GLFW build without replacing the staged runtime')
parser.add_argument('--width',type=int,default=960)
parser.add_argument('--height',type=int,default=540)
parser.add_argument('--output',type=Path,default=ROOT/'build/minecraft-display/benchmark.json')
args=parser.parse_args()
if not (2<=args.seconds<=120 and 1<=args.repeat<=20 and 640<=args.width<=2560 and 360<=args.height<=1600 and 0<=args.capture_fps<=240):
    parser.error('Invalid duration, repeat count, size or capture rate')
runtime=prepare(ROOT/'build/minecraft')
build=ROOT/'build/minecraft-display'
probe=build/'probe'
if not probe.is_file():parser.error('Build the probe with python3 tools/minecraft/test_display.py first')
glfw=args.glfw or ROOT/'build/linux-arm64/graphics-stage/opt/winoid/graphics/minecraft'
host=ROOT/'build/minecraft-gpu/host-test'
atomic=ctypes.CDLL('libatomic.so.1')
cas=getattr(atomic,'__atomic_compare_exchange_4')
cas.argtypes=[ctypes.c_void_p,ctypes.c_void_p,ctypes.c_uint32,ctypes.c_bool,ctypes.c_int,ctypes.c_int];cas.restype=ctypes.c_bool
store=getattr(atomic,'__atomic_store_4');store.argtypes=[ctypes.c_void_p,ctypes.c_uint32,ctypes.c_int]
reports=[]
def timeout(_signal,_frame):raise TimeoutError('Benchmark timed out')
signal.signal(signal.SIGALRM,timeout)
for repeat in range(args.repeat):
    for mode in args.backends:
        for sync in args.thread_sync if mode.endswith('-system') else ['1']:
            for readback in args.readback:
                with tempfile.TemporaryDirectory(prefix='winoid-benchmark-') as directory:
                    folder=Path(directory);server=None;child=None
                    clean={k:v for k,v in os.environ.items() if not k.startswith(('MESA_','GALLIUM_','WINOID_','LIBGL_','LD_','VK_'))}
                    host_log=(folder/'host.log').open('w+')
                    guest_log=(folder/'guest.log').open('w+')
                    usage=resource.getrusage(resource.RUSAGE_CHILDREN)
                    cpu_before=usage.ru_utime+usage.ru_stime
                    try:
                        signal.alarm(int(args.seconds)+60)
                        env=environment(mode,ROOT/'build/minecraft/stage',folder)
                        if mode.endswith('-system'):
                            socket=folder/'gpu.sock'
                            host_env={**clean,'LD_LIBRARY_PATH':str(ROOT/'build/minecraft/gpu-host-prefix/lib')+':'+str(host/'src'),
                                'LD_PRELOAD':str(ROOT/'build/minecraft/host-cpu.so'),'EGL_PLATFORM':'surfaceless','GALLIUM_DRIVER':'llvmpipe',
                                'LIBGL_ALWAYS_SOFTWARE':'1','LP_NUM_THREADS':'4','WINOID_GPU_PBUFFER':'1',
                                'WINOID_GPU_THREAD_SYNC':sync,'VTEST_SOCKET_NAME':str(socket)}
                            if mode=='zink-system':
                                host_env.update(WINOID_GPU_BACKEND='zink',WINOID_GL_LIBRARY=str(ROOT/'build/minecraft-zink-host/native/src/gallium/targets/osmesa/libwinoid_zink.so'),
                                    GALLIUM_DRIVER='zink',VK_DRIVER_FILES='/usr/share/vulkan/icd.d/lvp_icd.json',VK_ICD_FILENAMES='/usr/share/vulkan/icd.d/lvp_icd.json',
                                    NODEVICE_SELECT='1',MESA_GL_VERSION_OVERRIDE='3.3',MESA_GLSL_VERSION_OVERRIDE='330')
                            command=[str(host/'vtest/virgl_test_server'),'--no-fork','--no-loop-or-fork','--use-egl-surfaceless']
                            if mode=='gles-system':command.append('--use-gles')
                            server=subprocess.Popen(command,env=host_env,stdout=host_log,stderr=host_log)
                            deadline=time.monotonic()+10
                            while not socket.exists() and server.poll() is None and time.monotonic()<deadline:time.sleep(.01)
                            if not socket.exists():raise RuntimeError('Fixture server failed')
                            env['VTEST_SOCKET_NAME']=str(socket)
                        path=folder/'frames'
                        with path.open('w+b') as stream:
                            stream.truncate(4096+3*2560*1600*4)
                            with mmap.mmap(stream.fileno(),0) as memory:
                                env.update(PATH='/usr/bin:/bin',HOME=str(folder),WINOID_FRAME_FD='1',WINOID_FRAME_BOTTOM_UP='1',WINOID_FRAME_SHARED=str(path),
                                    WINOID_WIDTH=str(args.width),WINOID_HEIGHT=str(args.height),WINOID_PROBE_SECONDS=str(args.seconds),
                                    WINOID_READBACK=readback,WINOID_CAPTURE_FPS=str(args.capture_fps),WINOID_MAX_QUEUED_FRAMES=args.queue_depth)
                                if mode=='software':env['LD_PRELOAD']=str(ROOT/'build/minecraft/host-cpu.so')
                                paths=':'.join(map(str,[glfw,build,*library_directories(mode),runtime/'lib']))
                                child=subprocess.Popen([str(runtime/'lib/ld-linux-aarch64.so.1'),'--inhibit-cache','--library-path',paths,str(probe)],env=env,stdout=subprocess.PIPE,stderr=guest_log)
                                totals=[0]*12;frames=0
                                def read(n):
                                    data=bytearray()
                                    while len(data)<n:
                                        chunk=child.stdout.read(n-len(data))
                                        if not chunk:raise EOFError('Incomplete frame protocol')
                                        data.extend(chunk)
                                    return data
                                while True:
                                    first=child.stdout.read(1)
                                    if not first:break
                                    w,h,n=struct.unpack('<III',first+read(11));data=read(n)
                                    if w!=0:raise RuntimeError('Expected shared frame transport')
                                    if h==3:
                                        if n not in (44,48):raise RuntimeError('Rebuild GLFW and test_display.py before benchmarking')
                                        values=struct.unpack('<'+str(n//4)+'I',data)
                                        totals=[a+b for a,b in zip(totals,(*values,*([0] if n==44 else [])))]
                                    elif h==4:
                                        slot,w,h,_=struct.unpack('<4I',data)
                                        if slot>=3:raise RuntimeError('Invalid slot')
                                        address=ctypes.addressof(ctypes.c_char.from_buffer(memory))+slot*64
                                        expected=ctypes.c_uint32(2)
                                        if not cas(address,ctypes.byref(expected),3,False,2,0):raise RuntimeError('Invalid shared frame ownership')
                                        offset=4096+slot*2560*1600*4
                                        if memory[offset:offset+4]!=bytes([255,0,0,255]) or memory[offset+w*h*4-4:offset+w*h*4]!=bytes([0,0,255,255]):raise RuntimeError('Pixel mismatch')
                                        frames+=1;store(address,0,3)
                                if child.wait(timeout=10)!=0:raise RuntimeError('Probe failed')
                                if not frames or not totals[0]:raise RuntimeError('No measured frames')
                    except Exception:
                        guest_log.flush();guest_log.seek(0);print(guest_log.read(),flush=True)
                        host_log.flush();host_log.seek(0);print(host_log.read(),flush=True)
                        raise
                    finally:
                        signal.alarm(0)
                        if child and child.poll() is None:child.kill();child.wait()
                        if server:
                            server.terminate()
                            try:server.wait(timeout=5)
                            except subprocess.TimeoutExpired:server.kill();server.wait()
                        host_log.seek(0);host_text=host_log.read();guest_log.seek(0);guest_text=guest_log.read()
                        host_log.close();guest_log.close()
                    if server:
                        expected='threaded-eventfd' if sync=='1' else 'inline-poll'
                        if 'WINOID_GPU_FENCE_SYNC='+expected not in host_text:raise RuntimeError(host_text)
                    usage=resource.getrusage(resource.RUSAGE_CHILDREN)
                    cpu=usage.ru_utime+usage.ru_stime-cpu_before
                    count=int(next(line.split('=')[1] for line in guest_text.splitlines() if line.startswith('DISPLAY_PROBE_FRAMES=')))
                    duration=float(next(line.split('=')[1] for line in guest_text.splitlines() if line.startswith('DISPLAY_PROBE_SECONDS=')))
                    effective=next(line.split('=',1)[1] for line in guest_text.splitlines() if line.startswith('WINOID_DISPLAY_READBACK='))
                    assert effective==('synchronous' if readback=='sync' or server and readback!='force-pbo' else 'pbo-fence-ring'),guest_text
                    report=dict(backend=mode,threadSync=sync if server else None,readback=readback,effectiveReadback=effective,repeat=repeat+1,width=args.width,height=args.height,captureFps=args.capture_fps,queueDepth=args.queue_depth,
                        renderFps=count/duration,readbackFps=totals[2]*1e6/totals[0],cpuSeconds=cpu,cpuMsPerSwap=cpu*1000/count,
                        submitMsPerCapture=totals[4]/1000/max(1,totals[8]),mapMsPerCapture=totals[5]/1000/max(1,totals[8]),
                        gpuQueueMsPerSwap=totals[11]/1000/max(1,totals[1]),
                        backpressureDrops=totals[10],pixels=True,renderer=next((line.split('=',1)[1] for line in guest_text.splitlines() if line.startswith('DISPLAY_TEST_RENDERER=')),'unknown'))
                    reports.append(report);print(json.dumps(report),flush=True)
                    args.output.parent.mkdir(parents=True,exist_ok=True)
                    args.output.write_text(json.dumps(dict(scope='synthetic-clear-readback; host software fixtures unless a direct device backend was explicitly selected; no Android presentation',results=reports),indent=2)+'\n')
