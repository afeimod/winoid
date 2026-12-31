#define _GNU_SOURCE
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <dlfcn.h>
#include <sys/syscall.h>
#include <time.h>
#include <setjmp.h>
#include <pthread.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#ifdef __ANDROID__
#include <jni.h>
#include <android/native_window_jni.h>
#include <stdatomic.h>
JNIEXPORT jboolean JNICALL Java_com_winoid_desktop_MinecraftSharedFrames_acquire(JNIEnv *env,jclass cls,jobject memory,jint slot) {
    (void)cls;
    void *base=(*env)->GetDirectBufferAddress(env,memory);
    if(!base||slot<0||slot>=3||(*env)->GetDirectBufferCapacity(env,memory)<4096) return JNI_FALSE;
    _Atomic uint32_t *state=(_Atomic uint32_t *)((char *)base+slot*64);
    uint32_t expected=2;
    return atomic_compare_exchange_strong_explicit(state,&expected,3,memory_order_acquire,memory_order_relaxed)?JNI_TRUE:JNI_FALSE;
}
JNIEXPORT void JNICALL Java_com_winoid_desktop_MinecraftSharedFrames_release(JNIEnv *env,jclass cls,jobject memory,jint slot) {
    (void)cls;
    void *base=(*env)->GetDirectBufferAddress(env,memory);
    if(!base||slot<0||slot>=3||(*env)->GetDirectBufferCapacity(env,memory)<4096)return;
    atomic_store_explicit((_Atomic uint32_t *)((char *)base+slot*64),0,memory_order_release);
}
#endif
#include "opcodes.h"
static _Thread_local jmp_buf *failure;
static void wire_fail(void){longjmp(*failure,1);}
#define REQUIRE(ok) do{if(!(ok))wire_fail();}while(0)
#include "wire-common.h"
typedef struct {const uint8_t *p;size_t left;} Reader;
static const void *take_blob(Reader *r,size_t size){REQUIRE(size<=r->left);const void *value=r->p;r->p+=size;r->left-=size;return value;}
static uint32_t take_uint32_t(Reader *r){uint32_t value;memcpy(&value,take_blob(r,4),4);return value;}
static uint64_t take_uint64_t(Reader *r){uint64_t value;memcpy(&value,take_blob(r,8),8);return value;}
static float take_float(Reader *r){float value;memcpy(&value,take_blob(r,4),4);return value;}
static const char *take_string(Reader *r){const char *value=(const char*)r->p;const char *end=memchr(value,0,r->left);REQUIRE(end);take_blob(r,(size_t)(end-value)+1);return value;}
static void send_all(int fd,const void *data,size_t size){while(size){ssize_t n=send(fd,data,size,MSG_NOSIGNAL);if(n<0&&errno==EINTR)continue;REQUIRE(n>0);data=(const char*)data+n;size-=(size_t)n;}}
static void reply(int fd,const void *data,size_t size){REQUIRE(size<=WIRE_MAX);uint32_t length=size;send_all(fd,&length,4);send_all(fd,data,size);}
static int read_all(int fd,void *data,size_t size){while(size){ssize_t n=recv(fd,data,size,0);if(n<0&&errno==EINTR)continue;if(n<=0)return 0;data=(char*)data+n;size-=(size_t)n;}return 1;}
static pthread_mutex_t info_lock=PTHREAD_MUTEX_INITIALIZER;
static char current_renderer[256]="";
static long long current_frames;
static double current_fps;
static int current_hint;
typedef struct {void *session;int (*report)(void*,int64_t);void (*close)(void*);} Hint;
static Hint hint_start(int enabled){
    Hint result={0};
#ifdef __ANDROID__
    if(enabled){
        void *(*manager)(void)=dlsym(RTLD_DEFAULT,"APerformanceHint_getManager");
        void *(*create)(void*,const int32_t*,size_t,int64_t)=dlsym(RTLD_DEFAULT,"APerformanceHint_createSession");
        result.report=dlsym(RTLD_DEFAULT,"APerformanceHint_reportActualWorkDuration");
        result.close=dlsym(RTLD_DEFAULT,"APerformanceHint_closeSession");
        if(manager&&create&&result.report&&result.close){int32_t tid=syscall(SYS_gettid);void *m=manager();if(m)result.session=create(m,&tid,1,16666667);}
    }
#else
    (void)enabled;
#endif
    return result;
}
static double monotonic_s(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec+t.tv_nsec/1e9;}
static int execute(int fd,uint32_t code,Reader *r,int *alignment,EGLDisplay display,EGLSurface surface){
    jmp_buf jump;failure=&jump;if(setjmp(jump))return 0;
    int unpack_alignment=*alignment;
    switch(code){
#include "commands.inc"
    case OP_SWAP:{REQUIRE(r->left==0);REQUIRE(eglSwapBuffers(display,surface));uint32_t ack=1;reply(fd,&ack,4);break;}
    default:return 0;
    }
    *alignment=unpack_alignment;return r->left==0;
}
static int render(int fd,void *window,int pbuffer,int boost){
    EGLDisplay display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLContext context=EGL_NO_CONTEXT;EGLSurface surface=EGL_NO_SURFACE;
    uint8_t *bytes=NULL;int result=-1;Hint hint=hint_start(boost);double work=0;
    if(display==EGL_NO_DISPLAY||!eglInitialize(display,NULL,NULL))goto done;
    if(!eglBindAPI(EGL_OPENGL_ES_API))goto done;
    EGLint attributes[]={EGL_SURFACE_TYPE,pbuffer?EGL_PBUFFER_BIT:EGL_WINDOW_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_ES2_BIT,EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE};
    EGLConfig config;EGLint count=0;if(!eglChooseConfig(display,attributes,&config,1,&count)||!count)goto done;
    EGLint version[]={EGL_CONTEXT_CLIENT_VERSION,2,EGL_NONE};context=eglCreateContext(display,config,EGL_NO_CONTEXT,version);if(context==EGL_NO_CONTEXT)goto done;
    EGLint dimensions[]={EGL_WIDTH,640,EGL_HEIGHT,480,EGL_NONE};
    surface=pbuffer?eglCreatePbufferSurface(display,config,dimensions):eglCreateWindowSurface(display,config,(EGLNativeWindowType)window,NULL);
    if(surface==EGL_NO_SURFACE||!eglMakeCurrent(display,surface,surface,context))goto done;
    eglSwapInterval(display,1);
    const char *renderer=(const char*)glGetString(GL_RENDERER);
    pthread_mutex_lock(&info_lock);snprintf(current_renderer,sizeof current_renderer,"%s",renderer?renderer:"");current_frames=0;current_fps=0;current_hint=hint.session!=NULL;pthread_mutex_unlock(&info_lock);
    fprintf(stderr,"Winoid GLES renderer %s\n",renderer?renderer:"");
    size_t capacity=0;int alignment=4;long long frames=0,last_frames=0;double last=monotonic_s();
    uint32_t header[2];
    while(read_all(fd,header,8)){
        if(header[1]>WIRE_MAX){result=-2;break;}
        if(header[1]>capacity){void *next=realloc(bytes,header[1]);if(!next)break;bytes=next;capacity=header[1];}
        if(!read_all(fd,bytes,header[1]))break;
        Reader reader={bytes,header[1]};
        double began=hint.session?monotonic_s():0;
        if(!execute(fd,header[0],&reader,&alignment,display,surface)){fprintf(stderr,"Invalid GLES command %u\n",header[0]);result=-3;break;}
        if(hint.session)work+=monotonic_s()-began;
        if(header[0]==OP_SWAP){
            if(hint.session){hint.report(hint.session,work>0?(int64_t)(work*1e9):1);work=0;}
            frames++;double now=monotonic_s();
            if(now-last>=.5){pthread_mutex_lock(&info_lock);current_frames=frames;current_fps=(frames-last_frames)/(now-last);pthread_mutex_unlock(&info_lock);last_frames=frames;last=now;}
#ifdef WINOID_RENDER_CAPTURE
            if(getenv("WINOID_CAPTURE")&&frames%60==0){FILE *out=fopen(getenv("WINOID_CAPTURE"),"wb");if(out){uint8_t *image=malloc(640*480*4);if(image){glReadPixels(0,0,640,480,GL_RGBA,GL_UNSIGNED_BYTE,image);fwrite(image,1,640*480*4,out);free(image);}fclose(out);}}
#endif
        }
        result=0;
    }
    free(bytes);
done:
    if(hint.session)hint.close(hint.session);
    if(result<0)fprintf(stderr,"Winoid EGL error 0x%x, status %d\n",eglGetError(),result);
    shutdown(fd,SHUT_RDWR);
    if(display!=EGL_NO_DISPLAY){eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);if(surface!=EGL_NO_SURFACE)eglDestroySurface(display,surface);if(context!=EGL_NO_CONTEXT)eglDestroyContext(display,context);eglTerminate(display);}
    return result;
}
#ifdef __ANDROID__
JNIEXPORT jint JNICALL Java_com_winoid_desktop_NativeGles_render(JNIEnv *env,jobject self,jint fd,jobject surface,jboolean boost){
    (void)self;ANativeWindow *window=ANativeWindow_fromSurface(env,surface);if(!window)return -1;
    ANativeWindow_setBuffersGeometry(window,640,480,0);int status=render(fd,window,0,boost);ANativeWindow_release(window);return status;
}
JNIEXPORT jstring JNICALL Java_com_winoid_desktop_NativeGles_info(JNIEnv *env,jobject self){
    (void)self;char text[512];pthread_mutex_lock(&info_lock);
    // The renderer is a device driver string. Return tab-separated fields, without JSON interpolation.
    snprintf(text,sizeof text,"%lld\t%.2f\t%d\t%s",current_frames,current_fps,current_hint,current_renderer);pthread_mutex_unlock(&info_lock);return (*env)->NewStringUTF(env,text);
}
#endif
#if !defined(__ANDROID__) || defined(WINOID_RENDER_STANDALONE)
int main(int argc,char **argv){
    if(argc!=2)return 2;
    int server=socket(AF_UNIX,SOCK_STREAM,0);if(server<0)return 2;
    struct sockaddr_un address={.sun_family=AF_UNIX};if(strlen(argv[1])>=sizeof address.sun_path)return 2;size_t length=strlen(argv[1]);
    if(argv[1][0]=='@')memcpy(address.sun_path+1,argv[1]+1,length-1);else{strcpy(address.sun_path,argv[1]);unlink(argv[1]);}
    socklen_t address_size=offsetof(struct sockaddr_un,sun_path)+(argv[1][0]=='@'?length:length+1);
    if(bind(server,(struct sockaddr*)&address,address_size)||listen(server,1))return 2;
    int fd=accept(server,NULL,NULL);if(fd<0)return 2;int status=render(fd,NULL,1,0);close(fd);close(server);if(argv[1][0]!='@')unlink(argv[1]);return status;
}
#endif
