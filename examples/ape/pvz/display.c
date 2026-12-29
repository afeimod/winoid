// SDL2 offscreen frontend for the provided aarch64 executable. No shell commands or filesystem RPC.
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <unistd.h>
#include <fcntl.h>
#include <dlfcn.h>
#include <errno.h>
#include <string.h>
#include <pthread.h>
#include <time.h>

// Stable SDL2 ABI fields used here. All unneeded event fields are zero-filled.
typedef union {
    uint64_t padding[7];
    struct { uint32_t type, time, window, which, state; int x, y, dx, dy; } motion;
    struct { uint32_t type, time, window, which; uint8_t button, state, clicks, pad; int x, y; } button;
    struct { uint32_t type, time, window; uint8_t state, repeat, pad[2]; int scan, key; } keyboard;
    struct { uint32_t type, time, window; char value[32]; } text;
} Event;
extern int SDL_PushEvent(Event *);
extern uint32_t SDL_GetWindowID(void *);
extern void SDL_GL_GetDrawableSize(void *,int *,int *);
extern void *SDL_GL_GetProcAddress(const char *);
extern int SDL_GetScancodeFromKey(int);
#include "gles-client.h"
static pthread_t game_thread;
static uint64_t virtual_ns,real_anchor;
static unsigned speed_milli=1000;
static uint64_t real_ns(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return (uint64_t)t.tv_sec*1000000000+t.tv_nsec;}
static uint64_t game_ns(void){return virtual_ns+(real_ns()-real_anchor)*speed_milli/1000;}
static void set_speed(unsigned speed){virtual_ns=game_ns();real_anchor=real_ns();speed_milli=speed;}
uint32_t SDL_GetTicks(void){
    if(pthread_equal(pthread_self(),game_thread))return game_ns()/1000000;
    return ((uint32_t(*)(void))dlsym(RTLD_NEXT,"SDL_GetTicks"))();
}
uint64_t SDL_GetPerformanceCounter(void){
    if(pthread_equal(pthread_self(),game_thread))return game_ns();
    return ((uint64_t(*)(void))dlsym(RTLD_NEXT,"SDL_GetPerformanceCounter"))();
}
uint64_t SDL_GetPerformanceFrequency(void){
    if(pthread_equal(pthread_self(),game_thread))return 1000000000;
    return ((uint64_t(*)(void))dlsym(RTLD_NEXT,"SDL_GetPerformanceFrequency"))();
}
void SDL_Delay(uint32_t ms){
    if(pthread_equal(pthread_self(),game_thread)&&speed_milli>1000)ms=(uint64_t)ms*1000/speed_milli;
    ((void(*)(uint32_t))dlsym(RTLD_NEXT,"SDL_Delay"))(ms);
}
static int frames;
static uint32_t window=1;
static pthread_mutex_t output=PTHREAD_MUTEX_INITIALIZER;
static void send_bytes(const void *buf, size_t size){
    while(size){
        ssize_t n=write(frames,buf,size);
        if(n<0 && errno==EINTR)continue;
        if(n<=0)_exit(0);
        buf=(const char*)buf+n;size-=n;
    }
}
static void packet(uint32_t width, uint32_t height, const void *pixels,uint32_t length){
    uint32_t header[]={width,height,length};
    pthread_mutex_lock(&output);
    send_bytes(header,sizeof header);send_bytes(pixels,length);
    pthread_mutex_unlock(&output);
}
__attribute__((constructor)) static void start(void){
    game_thread=pthread_self();real_anchor=real_ns();
    frames=dup(1);dup2(2,1);
    const char *address=getenv("WINOID_GLES_SOCKET");
    if(address&&*address)gpu_connect(address);
    fcntl(0,F_SETFL,fcntl(0,F_GETFL)|O_NONBLOCK);
}
int SDL_PollEvent(Event *event){
    static int (*poll)(Event*);
    if(!poll)poll=dlsym(RTLD_NEXT,"SDL_PollEvent");
    static uint8_t command[12];static int used,buttons,previousX,previousY;
    while(1){
        int n=read(0,command+used,12-used);
        if(n==0)_exit(0);
        if(n<0)break;
        used+=n;if(used!=12)continue;
        int32_t data[3];memcpy(data,command,12);used=0;
        int type=data[0],x=data[1],y=data[2];Event e={0};
        if(type==8){if(x>=1000&&x<=3000)set_speed(x);continue;}
        if(type==0){e.motion.type=0x100;}
        else if(type==1){
            e.motion.type=0x400;e.motion.window=window;e.motion.state=buttons;
            e.motion.x=x;e.motion.y=y;e.motion.dx=x-previousX;e.motion.dy=y-previousY;
            previousX=x;previousY=y;
        }else if(type<=5){
            int down=type==2||type==4,button=type>=4?3:1;
            if(down)buttons|=1<<(button-1);else buttons&=~(1<<(button-1));
            e.button.type=down?0x401:0x402;e.button.window=window;
            e.button.button=button;e.button.state=down;e.button.clicks=1;e.button.x=x;e.button.y=y;
        }else{
            e.keyboard.type=type==6?0x300:0x301;e.keyboard.window=window;e.keyboard.state=type==6;
            e.keyboard.key=x;e.keyboard.scan=SDL_GetScancodeFromKey(x);
        }
        SDL_PushEvent(&e);
        if(type==6 && x>=32 && x<=126){
            Event text={0};text.text.type=0x303;text.text.window=window;
            text.text.value[0]=(char)x;SDL_PushEvent(&text);
        }
    }
    return poll(event);
}
void SDL_GL_SwapWindow(void *w){
    if(gpu_fd>=0){
        gpu_swap();static uint64_t sequence;sequence++;packet(0,1,&sequence,8);return;
    }
    static void (*swap)(void*);
    static void (*pixels)(int,int,int,int,unsigned,unsigned,void*);
    static uint8_t *rgba;static size_t capacity;
    static long last;
    if(!swap){
        swap=dlsym(RTLD_NEXT,"SDL_GL_SwapWindow");
        pixels=SDL_GL_GetProcAddress("glReadPixels");
    }
    window=SDL_GetWindowID(w);
    struct timespec ts;clock_gettime(CLOCK_MONOTONIC,&ts);
    long now=ts.tv_sec*1000+ts.tv_nsec/1000000;
    if(now-last>=33 && pixels){
        last=now;int width=0,height=0;SDL_GL_GetDrawableSize(w,&width,&height);
        if(width>0&&height>0&&width<=4096&&height<=4096){
            size_t size=width*height*4;
            if(size>capacity){rgba=realloc(rgba,size);capacity=size;if(!rgba)_exit(1);}
            pixels(0,0,width,height,0x1908,0x1401,rgba);
            packet(width,height,rgba,size);
        }
    }
    swap(w);
}

typedef struct {
    int freq; uint16_t format; uint8_t channels,silence;uint16_t samples,pad;uint32_t size;
    void (*callback)(void *,uint8_t *,int);void *userdata;
} AudioSpec;
static AudioSpec original;
static void mix(void *ignored,uint8_t *data,int len){
    original.callback(original.userdata,data,len);
    packet(0,original.freq,data,len);
}
uint32_t SDL_OpenAudioDevice(const char *name,int capture,const AudioSpec *desired,AudioSpec *obtained,int changes){
    uint32_t (*openDevice)(const char*,int,const AudioSpec*,AudioSpec*,int)=dlsym(RTLD_NEXT,"SDL_OpenAudioDevice");
    fprintf(stderr,"SDL audio %d Hz %x/%d\n",desired->freq,desired->format,desired->channels);
    if(!capture&&desired->callback&&desired->format==0x8010&&desired->channels==2){
        original=*desired;AudioSpec spec=*desired;spec.callback=mix;
        return openDevice(name,0,&spec,obtained,0);
    }
    return openDevice(name,capture,desired,obtained,changes);
}
// The desktop owns window scaling, not SDL's virtual 1024x768 display.
void *SDL_CreateWindow(const char *title,int x,int y,int width,int height,uint32_t flags){
    void *(*create)(const char*,int,int,int,int,uint32_t)=dlsym(RTLD_NEXT,"SDL_CreateWindow");
    return create(title,x,y,640,480,flags & ~(gpu_fd>=0?0x1003u:0x1001u));
}
int SDL_SetWindowFullscreen(void *window,uint32_t flags){return 0;}

void *SDL_GL_GetProcAddress(const char *name){
    if(gpu_fd>=0){void *proc=bridge_proc(name);if(!proc)fprintf(stderr,"Unknown GLES symbol %s\n",name);return proc;}
    return ((void*(*)(const char*))dlsym(RTLD_NEXT,"SDL_GL_GetProcAddress"))(name);
}
void *SDL_GL_CreateContext(void *window){
    if(gpu_fd>=0)return (void*)1;
    return ((void*(*)(void*))dlsym(RTLD_NEXT,"SDL_GL_CreateContext"))(window);
}
void SDL_GL_DeleteContext(void *context){if(gpu_fd<0)((void(*)(void*))dlsym(RTLD_NEXT,"SDL_GL_DeleteContext"))(context);}
int SDL_GL_SetAttribute(int key,int value){
    if(gpu_fd>=0)return 0;
    return ((int(*)(int,int))dlsym(RTLD_NEXT,"SDL_GL_SetAttribute"))(key,value);
}
int SDL_GL_SetSwapInterval(int interval){
    if(gpu_fd>=0)return 0;
    return ((int(*)(int))dlsym(RTLD_NEXT,"SDL_GL_SetSwapInterval"))(interval);
}

char *SDL_GetBasePath(void){
    const char *path=getenv("WINOID_APP_DIR");
    if(path&&*path){size_t n=strlen(path);char *value=malloc(n+2);if(!value)return NULL;memcpy(value,path,n);value[n]='/';value[n+1]=0;return value;}
    return ((char*(*)(void))dlsym(RTLD_NEXT,"SDL_GetBasePath"))();
}
