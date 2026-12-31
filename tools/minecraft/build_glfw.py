#!/usr/bin/env python3
"""Build the host-shipped Minecraft GLFW adapter independently of the game APE."""
import argparse,hashlib,shutil,subprocess,tarfile
from pathlib import Path
ROOT=Path(__file__).resolve().parents[2]
BUILD=ROOT/'build/minecraft-glfw'
GLFW_SHA='c038d34200234d071fae9345bc455e4a8f2f544ab60150765d7704e08f3dac01'
def digest(path):return hashlib.sha256(path.read_bytes()).hexdigest()
def run(*args):subprocess.run(list(map(str,args)),check=True)
def replace(path,old,new):
 s=path.read_text();assert old in s,(path,old);path.write_text(s.replace(old,new))

def build(destination, notices):
 archive=ROOT/'build/minecraft/glfw-3.4.tar.gz'
 BUILD.mkdir(parents=True,exist_ok=True)
 if not archive.exists() or digest(archive)!=GLFW_SHA:raise SystemExit('Provide pinned GLFW 3.4 source at '+str(archive))
 src=BUILD/'glfw-3.4'
 if src.exists():shutil.rmtree(src)
 with tarfile.open(archive) as f:f.extractall(BUILD,filter='data')
 replace(src/'src/init.c','_glfw.hints.init = _glfwInitHints;','_glfw.hints.init = _glfwInitHints;\n    _glfw.hints.init.platformID = GLFW_PLATFORM_NULL;')
 replace(src/'src/init.c','if (_glfwErrorCallback)\n        _glfwErrorCallback(code, description);',
 '''if (getenv("WINOID_FRAME_FD"))
        fprintf(stderr,"WINOID_GLFW_ERROR=%d %s\\n",code,description);
    if (_glfwErrorCallback)
        _glfwErrorCallback(code, description);''')
 replace(src/'src/window.c','ctxconfig = _glfw.hints.context;','ctxconfig = _glfw.hints.context;\n    ctxconfig.source = GLFW_EGL_CONTEXT_API;\n    width = winoidWidth(); height = winoidHeight(); monitor = NULL;')
 replace(src/'src/egl_context.c','& EGL_WINDOW_BIT','& (_glfw.platform.platformID == GLFW_PLATFORM_NULL ? 1 : EGL_WINDOW_BIT)')
 replace(src/'src/egl_context.c','#include "internal.h"','#include "internal.h"\n#include "winoid-egl-compat.h"\n#include <stdlib.h>')
 shutil.copyfile(ROOT/'examples/ape/minecraft/egl-compat.h',src/'src/winoid-egl-compat.h')
 shutil.copyfile(ROOT/'examples/ape/minecraft/readback.h',src/'src/readback.h')
 replace(src/'src/egl_context.c',
 '''window->context.egl.handle = eglCreateContext(_glfw.egl.display,
                                                  config, share, attribs);''',
 '''EGLint winoidContextError=EGL_SUCCESS;
    window->context.egl.handle = winoidCreateContext(_glfw.egl.display,
        config, share, attribs, _glfw.egl.CreateContext, _glfw.egl.GetError,
        getenv("VTEST_SOCKET_NAME") != NULL, &winoidContextError);''')
 replace(src/'src/egl_context.c','"EGL: Failed to create context: %s",\n                        getEGLErrorString(eglGetError())','"EGL: Failed to create context: %s",\n                        getEGLErrorString(winoidContextError)')
 replace(src/'src/egl_context.c','if (_glfw.egl.platform && _glfw.egl.platform != EGL_PLATFORM_ANGLE_ANGLE)',
 '''if (_glfw.platform.platformID == GLFW_PLATFORM_NULL)
    {
        typedef EGLSurface (*CreatePbuffer)(EGLDisplay,EGLConfig,const EGLint*);
        CreatePbuffer create = (CreatePbuffer)_glfwPlatformGetModuleSymbol(_glfw.egl.handle,"eglCreatePbufferSurface");
        const EGLint pbuffer[] = {0x3057,window->null.width,0x3056,window->null.height,EGL_NONE};
        window->context.egl.surface = create(_glfw.egl.display,config,pbuffer);
    }
    else if (_glfw.egl.platform && _glfw.egl.platform != EGL_PLATFORM_ANGLE_ANGLE)''')
 context=src/'src/context.c'
 head,needle,tail=context.read_text().rpartition('window->context.swapBuffers(window);')
 assert needle and 'GLFWAPI void glfwSwapBuffers' in head
 context.write_text(head+'winoidFrame(window);\n    '+needle+tail)
 replace(src/'src/null_window.c','void _glfwPollEventsNull(void)\n{\n}', 'void _glfwPollEventsNull(void)\n{\n    winoidPoll();\n}')
 replace(src/'src/null_window.c','if (window->null.width != width || window->null.height != height)','width = winoidWidth(); height = winoidHeight();\n    if (window->null.width != width || window->null.height != height)')
 replace(src/'src/null_window.c','window->null.width = mode.width;','window->null.width = winoidWidth();')
 replace(src/'src/null_window.c','window->null.height = mode.height;','window->null.height = winoidHeight();')
 replace(src/'src/null_window.c','window->null.width = width;\n        window->null.height = height;', 'if (!winoidResize(window,width,height)) return;\n        window->null.width = width;\n        window->null.height = height;')
 replace(src/'src/null_monitor.c','mode.width = 1920;', 'mode.width = winoidWidth();')
 replace(src/'src/null_monitor.c','mode.height = 1080;', 'mode.height = winoidHeight();')
 with (src/'src/internal.h').open('a') as f:f.write('\nvoid winoidFrame(_GLFWwindow*);\nvoid winoidPoll(void);\nint winoidWidth(void);\nint winoidHeight(void);\nint winoidResize(_GLFWwindow*,int,int);\n')
 (src/'src/winoid.c').write_text('#include "internal.h"\n#include <stdlib.h>\n#include <string.h>\n'+(ROOT/'examples/ape/minecraft/display.c').read_text())
 replace(src/'src/CMakeLists.txt','context.c init.c input.c','winoid.c context.c init.c input.c')
 run('cmake','-S',src,'-B',BUILD/'glfw-build','-DBUILD_SHARED_LIBS=ON','-DGLFW_BUILD_X11=OFF','-DGLFW_BUILD_WAYLAND=OFF','-DGLFW_BUILD_EXAMPLES=OFF','-DGLFW_BUILD_TESTS=OFF','-DGLFW_BUILD_DOCS=OFF','-DCMAKE_BUILD_TYPE=Release')
 run('cmake','--build',BUILD/'glfw-build','-j3')
 destination.parent.mkdir(parents=True,exist_ok=True)
 shutil.copyfile(BUILD/'glfw-build/src/libglfw.so.3.4',destination)
 notices.mkdir(parents=True,exist_ok=True)
 shutil.copyfile(src/'LICENSE.md',notices/'GLFW-LICENSE.md')
 with tarfile.open(notices/'glfw-3.4-winoid-source.tar.gz','w:gz') as out:out.add(src,arcname='glfw-3.4-winoid')

if __name__=='__main__':
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('--output',required=True,type=Path);a=p.parse_args()
 build(a.output,a.output.parent/'notices')
