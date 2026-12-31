#!/usr/bin/env python3
"""Exercise the actual GLFW PBO ring, frame orientation, resize and shared slots."""
import ctypes
import json
import mmap
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import time
from renderer_config import environment, graphics_directory, library_directories
from runtime_config import prepare

ROOT=Path(__file__).resolve().parents[2]
BUILD=ROOT/'build/minecraft-display'
BUILD.mkdir(parents=True,exist_ok=True)
runtime=prepare(ROOT/'build/minecraft')
glfw=ROOT/'build/linux-arm64/graphics-stage/opt/winoid/graphics/minecraft'
(BUILD/'libglfw.so.3').unlink(missing_ok=True)
(BUILD/'libglfw.so.3').symlink_to(glfw/'libglfw.so')
subprocess.run(['gcc','-O2','-Wall','-Wextra','-Werror','-I'+str(ROOT/'build/minecraft-glfw/glfw-3.4/include'),
    str(Path(__file__).with_name('DisplayProbe.c')),'-L'+str(glfw),'-lglfw','-lGL','-o',str(BUILD/'probe')],check=True)
atomic=ctypes.CDLL('libatomic.so.1')
cas=getattr(atomic,'__atomic_compare_exchange_4')
cas.argtypes=[ctypes.c_void_p,ctypes.c_void_p,ctypes.c_uint32,ctypes.c_bool,ctypes.c_int,ctypes.c_int]
cas.restype=ctypes.c_bool
store=getattr(atomic,'__atomic_store_4');store.argtypes=[ctypes.c_void_p,ctypes.c_uint32,ctypes.c_int]
reports=[]
cases=[('sync',False,False,False,0,False),('sync',True,True,False,0,False),('async',False,False,False,0,False),('async',True,False,False,0,False),('async',True,True,False,0,False),('async',True,True,True,0,False),
       ('sync',True,True,False,15,False),('async',True,True,False,15,False),
       ('sync',True,True,False,0,True),('async',True,True,False,0,True)]
for mode,bottom,shared,slow,cap,hold in cases:
    with tempfile.TemporaryDirectory(prefix='minecraft-display-') as directory:
        folder=Path(directory); env=environment('software',BUILD,folder)
        env.update(PATH='/usr/bin:/bin',HOME=str(folder),WINOID_FRAME_FD='1',WINOID_WIDTH='640',WINOID_HEIGHT='360',
                   WINOID_READBACK=mode,WINOID_CAPTURE_FPS=str(cap),LD_PRELOAD=str(ROOT/'build/minecraft/host-cpu.so'))
        if bottom:env['WINOID_FRAME_BOTTOM_UP']='1'
        memory=None
        if shared:
            path=folder/'frames';path.touch()
            with path.open('r+b') as f:f.truncate(4096+3*2560*1600*4);memory=mmap.mmap(f.fileno(),0)
            env['WINOID_FRAME_SHARED']=str(path)
        paths=':'.join(map(str,[BUILD,glfw,*library_directories('software'),runtime/'lib']))
        child=subprocess.Popen([str(runtime/'lib/ld-linux-aarch64.so.1'),'--inhibit-cache','--library-path',paths,str(BUILD/'probe')],
                               env=env,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
        frames=0;metrics=0;drops=0;swaps=0;pressure=0;issued=0;sizes=set();held=[];held_at=0;released=False
        def read(n):
            result=bytearray()
            while len(result)<n:
                data=child.stdout.read(n-len(result))
                if not data:break
                result.extend(data)
            return result
        while True:
            if held and time.monotonic()-held_at>.3:
                for address in held:store(address,0,3)
                held.clear();released=True
            header=read(12)
            if not header:break
            assert len(header)==12
            w,h,n=struct.unpack('<III',header);payload=read(n);assert len(payload)==n
            if w==0:
                if h==3:
                    metrics+=1;assert n==48;values=struct.unpack('<12I',payload);drops+=values[3];swaps+=values[1];issued+=values[9];pressure+=values[10];continue
                if h==2:assert n==4;continue
                assert shared and h==4 and n==16
                slot,w,h,_=struct.unpack('<4I',payload);assert slot<3
                expected=ctypes.c_uint32(2)
                address=ctypes.addressof(ctypes.c_char.from_buffer(memory))+slot*64
                assert cas(address,ctypes.byref(expected),3,False,2,0)
                if slow:time.sleep(.05)
                offset=4096+slot*2560*1600*4;payload=memory[offset:offset+w*h*4]
                if hold and not released:
                    if not held:held_at=time.monotonic()
                    held.append(address)
                else:store(address,0,3)
            assert n==w*h*4 or shared
            first=payload[:4];last=payload[-4:]
            expected_first=bytes([255,0,0,255] if bottom else [0,0,255,255])
            expected_last=bytes([0,0,255,255] if bottom else [255,0,0,255])
            if first!=expected_first or last!=expected_last:
                child.kill();child.wait();raise AssertionError((mode,bottom,shared,frames,w,h,first,last,child.stderr.read().decode()))
            sizes.add((w,h));frames+=1
        result=child.wait(timeout=10);log=child.stderr.read().decode();print(log,end='')
        assert result==0 and frames>=(10 if slow or cap else 40) and metrics>=1 and sizes=={(640,360),(800,450)},(result,frames,metrics,sizes,log)
        if cap:assert frames<40 and swaps>frames, (frames,swaps,log)
        if slow:assert drops>0
        if hold:assert released and pressure>0 and issued<swaps,(pressure,issued,swaps)
        assert 'DISPLAY_STATE_RESTORE=passed' in log
        if shared:assert 'WINOID_DISPLAY_TRANSPORT=shared-rgba-ring' in log;memory.close()
        reports.append(dict(readback=mode,bottomUp=bottom,shared=shared,slowConsumer=slow,captureFps=cap,heldSlots=hold,backpressureDrops=pressure,drops=drops,frames=frames,metrics=metrics,resize=True,pixels=True,stateRestored=True))
(BUILD/'result.json').write_text(json.dumps(reports,indent=2)+'\n')
print('DISPLAY_TESTS_PASSED (software GL; no Android presentation coverage)')
