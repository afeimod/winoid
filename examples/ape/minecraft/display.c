/* Winoid's additions to GLFW 3.4: resizable RGBA stream and input.
 * Included in the modified GLFW source; upstream code retains its zlib license. */
#include <unistd.h>
#include <fcntl.h>
#include <stdint.h>
#include <errno.h>
#include <time.h>
#include <stdio.h>

static int outputFd = -1;
#define MAX_WIDTH 2560
#define MAX_HEIGHT 1600
static unsigned char pixels[MAX_WIDTH * MAX_HEIGHT * 4], flipped[MAX_WIDTH * MAX_HEIGHT * 4];
#include "readback.h"
static int targetWidth, targetHeight;
int winoidWidth(void) { if (!targetWidth) { const char* v=getenv("WINOID_WIDTH"); targetWidth=v?atoi(v):960; if(targetWidth<640||targetWidth>MAX_WIDTH)targetWidth=960; } return targetWidth; }
int winoidHeight(void) { if (!targetHeight) { const char* v=getenv("WINOID_HEIGHT"); targetHeight=v?atoi(v):540; if(targetHeight<360||targetHeight>MAX_HEIGHT)targetHeight=540; } return targetHeight; }
int winoidResize(_GLFWwindow* window,int width,int height)
{
    typedef EGLSurface (*CreatePbuffer)(EGLDisplay,EGLConfig,const EGLint*);
    typedef EGLBoolean (*ChooseConfig)(EGLDisplay,const EGLint*,EGLConfig*,EGLint,EGLint*);
    typedef EGLBoolean (*QueryContext)(EGLDisplay,EGLContext,EGLint,EGLint*);
    CreatePbuffer create=(CreatePbuffer)_glfwPlatformGetModuleSymbol(_glfw.egl.handle,"eglCreatePbufferSurface");
    QueryContext query=(QueryContext)_glfwPlatformGetModuleSymbol(_glfw.egl.handle,"eglQueryContext");
    ChooseConfig choose=(ChooseConfig)_glfwPlatformGetModuleSymbol(_glfw.egl.handle,"eglChooseConfig");
    EGLint configId=0,count=0; EGLConfig config;
    if(!query(_glfw.egl.display,window->context.egl.handle,0x3028,&configId))return 0;
    const EGLint attrs[]={0x3028,configId,EGL_NONE};
    if(!choose(_glfw.egl.display,attrs,&config,1,&count)||!count)return 0;
    const EGLint size[]={0x3057,width,0x3056,height,EGL_NONE};
    EGLSurface next=create(_glfw.egl.display,config,size);
    if(!next){fprintf(stderr,"WINOID_DISPLAY_ERROR=pbuffer_resize\n");return 0;}
    EGLSurface old=window->context.egl.surface;
    if(!eglMakeCurrent(_glfw.egl.display,next,next,window->context.egl.handle)){eglDestroySurface(_glfw.egl.display,next);fprintf(stderr,"WINOID_DISPLAY_ERROR=make_current\n");return 0;}
    window->context.egl.surface=next;eglDestroySurface(_glfw.egl.display,old);
    fprintf(stderr,"WINOID_DISPLAY_SIZE=%dx%d\n",width,height);return 1;
}
static int32_t command[3];
static size_t commandBytes;
static _GLFWwindow* activeWindow;
static _GLFWwindow* sizedWindow;
extern void winoidAudio(int) __attribute__((weak));

static int writeAll(int fd, const void* data, size_t size)
{
    const char* p = data;
    while (size) {
        ssize_t n = write(fd, p, size);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return 0;
        p += n; size -= n;
    }
    return 1;
}

void winoidFrame(_GLFWwindow* window)
{
    activeWindow=window;
    if (outputFd < 0) {
        const char* value = getenv("WINOID_FRAME_FD");
        if (!value) return;
        outputFd = atoi(value);
        fcntl(STDIN_FILENO, F_SETFL, fcntl(STDIN_FILENO, F_GETFL) | O_NONBLOCK);
    }
    winoidReadback(window, outputFd);
    winoidLimitGpuQueue(window);
    const uint32_t mode[] = {0,2,4,window->cursorMode==GLFW_CURSOR_DISABLED};
    writeAll(outputFd, mode, sizeof(mode));
    if(winoidAudio) winoidAudio(outputFd);
    winoidMetrics(outputFd);
}

void winoidPoll(void)
{
    _GLFWwindow* w = activeWindow;
    if (!w || outputFd < 0) return;
    /* The Java caller caches its requested size before registering callbacks. */
    if(sizedWindow!=w && w->callbacks.size) {
        _glfwInputFramebufferSize(w,w->null.width,w->null.height);
        _glfwInputWindowSize(w,w->null.width,w->null.height);sizedWindow=w;
    }
    for (int count=0; count<512; count++) {
        ssize_t n=read(STDIN_FILENO, (char*)command+commandBytes, sizeof(command)-commandBytes);
        if (n<0 && errno==EINTR) continue;
        if (n<=0) { if(n==0) _glfwInputWindowCloseRequest(w); break; }
        commandBytes += n;
        if (commandBytes != sizeof(command)) continue;
        commandBytes=0;
        const int op=command[0], x=command[1], y=command[2];
        if(getenv("WINOID_INPUT_TRACE")) fprintf(stderr,"INPUT %d %d %d window=%p cursor=%p mouse=%p size=%dx%d\n",op,x,y,(void*)w,(void*)w->callbacks.cursorPos,(void*)w->callbacks.mouseButton,w->null.width,w->null.height);
        if(op==12 && x>=640 && x<=MAX_WIDTH && y>=360 && y<=MAX_HEIGHT) {
            targetWidth=x;targetHeight=y;_glfwSetWindowSizeNull(w,x,y);
        }
        else if(op==0) _glfwInputWindowCloseRequest(w);
        else if(op==1) {
            if(w->cursorMode==GLFW_CURSOR_DISABLED) {
                _glfwInputCursorPos(w,w->virtualCursorPosX+x,w->virtualCursorPosY+y);
            } else { _glfwSetCursorPosNull(w,x,y); _glfwInputCursorPos(w,x,y); }
        }
        else if(op==2 || op==3 || op==4 || op==5)
            _glfwInputMouseClick(w,op>=4?GLFW_MOUSE_BUTTON_RIGHT:GLFW_MOUSE_BUTTON_LEFT,op%2==0?GLFW_PRESS:GLFW_RELEASE,0);
        else if(op==6 || op==7) {
            if(x>=GLFW_KEY_SPACE && x<=GLFW_KEY_LAST)
                _glfwInputKey(w,x,_glfwGetKeyScancodeNull(x),op==6?GLFW_PRESS:GLFW_RELEASE,y);
        }
        else if(op==9 && x>=32 && x<=0x10FFFF) _glfwInputChar(w,x,0,GLFW_TRUE);
        else if(op==10) _glfwInputScroll(w,x,y);
        else if(op==11) {
            for(int k=GLFW_KEY_SPACE;k<=GLFW_KEY_LAST;k++)
                if(w->keys[k]) _glfwInputKey(w,k,_glfwGetKeyScancodeNull(k),GLFW_RELEASE,0);
            for(int k=0;k<=GLFW_MOUSE_BUTTON_LAST;k++)
                if(w->mouseButtons[k]) _glfwInputMouseClick(w,k,GLFW_RELEASE,0);
        }
        /* Let the Java event loop observe each edge before its matching release. */
        if(op>=2 && op<=7) break;
    }
}
