#!/usr/bin/env python3
"""Check context fallback and the actual LWJGL JNI dialog bridge without a shell."""
from pathlib import Path
import os,subprocess
from runtime_config import prepare as prepare_runtime

ROOT=Path(__file__).resolve().parents[2]
BUILD=ROOT/'build/minecraft/compat-tests'
GAME=Path(os.environ.get('MC_GAME',ROOT/'build/minecraft/stage'))
BUILD.mkdir(parents=True,exist_ok=True)
def run(*args,**kwargs):
    return subprocess.run(list(map(str,args)),check=True,**kwargs)
run('gcc','-std=c11','-O2','-Wall','-Wextra','-Werror',
    '-I'+str(ROOT/'examples/ape/minecraft'),ROOT/'tools/minecraft/compat-test.c','-o',BUILD/'egl-test')
run(BUILD/'egl-test')
classpath=os.pathsep.join(map(str,[GAME/'client/libraries/lwjgl-3.3.3.jar',GAME/'client/libraries/lwjgl-tinyfd-3.3.3.jar',BUILD]))
run('javac','-cp',classpath,'-d',BUILD,ROOT/'tools/minecraft/CompatDialogProbe.java')
# Any attempt to probe osascript/zenity via a desktop shell must fail the test.
(BUILD/'no-popen.c').write_text('#include <stdio.h>\n#include <unistd.h>\nFILE *popen(const char *a,const char *b){(void)a;(void)b;_exit(88);return NULL;}\n')
run('gcc','-shared','-fPIC',BUILD/'no-popen.c','-o',BUILD/'no-popen.so')
runtime=prepare_runtime(ROOT/'build/minecraft')
loader=runtime/'lib/ld-linux-aarch64.so.1'
paths=':'.join(str(p) for p in [runtime/'lib',GAME/'lib',GAME/'java/lib',GAME/'java/lib/server'])
result=run(loader,'--inhibit-cache','--library-path',paths,'--preload',BUILD/'no-popen.so',GAME/'java/bin/java',
    '-Djava.awt.headless=true','-Dorg.lwjgl.librarypath='+str(GAME/'lib'),
    '-cp',classpath,'CompatDialogProbe',
    capture_output=True,text=True,env={**os.environ,'LANG':'C.UTF-8'})
print(result.stdout,end='');print(result.stderr,end='')
assert 'TINYFD_COMPAT_TESTS_PASSED' in result.stdout
assert 'WINOID_DIALOG_MESSAGE=EGL: Failed to create context: injected regression test' in result.stderr
assert 'Incompatible Java and native library versions' not in result.stderr
