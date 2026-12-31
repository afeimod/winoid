/* Route the supplied OpenAL Soft library through its loopback mixer to Android PCM. */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdint.h>
#include <string.h>
#include <time.h>
#include <stdlib.h>
#include <unistd.h>
#include <errno.h>
#include <pthread.h>
extern void* alcLoopbackOpenDeviceSOFT(const char*);
extern void alcRenderSamplesSOFT(void*,void*,int);
static void* device;
static struct timespec previous;
static pthread_mutex_t lock=PTHREAD_MUTEX_INITIALIZER;
void* alcOpenDevice(const char* name) { (void)name;pthread_mutex_lock(&lock);device=alcLoopbackOpenDeviceSOFT(NULL);void* result=device;pthread_mutex_unlock(&lock);return result; }
int alcCloseDevice(void* dev) {
    typedef int (*Close)(void*);
    pthread_mutex_lock(&lock);if(device==dev)device=NULL;
    int result=((Close)dlsym(RTLD_NEXT,"alcCloseDevice"))(dev);
    pthread_mutex_unlock(&lock);return result;
}
void* alcCreateContext(void* dev,const int* attrs) {
    typedef void* (*Create)(void*,const int*);
    Create real=(Create)dlsym(RTLD_NEXT,"alcCreateContext");
    int options[128],i=0;
    if(attrs) for(int n=0;n<100 && attrs[n];n+=2) {
        if(attrs[n]!=0x1007 && attrs[n]!=0x1990 && attrs[n]!=0x1991) {options[i++]=attrs[n];options[i++]=attrs[n+1];}
    }
    options[i++]=0x1007;options[i++]=44100; /* ALC_FREQUENCY */
    options[i++]=0x1990;options[i++]=0x1501; /* ALC_FORMAT_CHANNELS_SOFT, stereo */
    options[i++]=0x1991;options[i++]=0x1402; /* ALC_FORMAT_TYPE_SOFT, short */
    options[i]=0;
    return real(dev,options);
}
void* alcGetProcAddress(void* dev,const char* name) {
    typedef void* (*Get)(void*,const char*);
    if(!strcmp(name,"alcOpenDevice"))return alcOpenDevice;
    if(!strcmp(name,"alcCreateContext"))return alcCreateContext;
    if(!strcmp(name,"alcCloseDevice"))return alcCloseDevice;
    return ((Get)dlsym(RTLD_NEXT,"alcGetProcAddress"))(dev,name);
}
void winoidAudio(int fd) {
    pthread_mutex_lock(&lock);
    if(!device){pthread_mutex_unlock(&lock);return;}
    struct timespec now;clock_gettime(CLOCK_MONOTONIC,&now);
    if(!previous.tv_sec){previous=now;pthread_mutex_unlock(&lock);return;}
    int samples=(int)(((now.tv_sec-previous.tv_sec)+(now.tv_nsec-previous.tv_nsec)/1e9)*44100);
    if(samples<1){pthread_mutex_unlock(&lock);return;}
    previous=now;if(samples>4410)samples=4410;
    int16_t pcm[4410*2];alcRenderSamplesSOFT(device,pcm,samples);
    pthread_mutex_unlock(&lock);
    uint32_t header[]={0,44100,(uint32_t)samples*4};
    const void* blocks[]={header,pcm};size_t sizes[]={sizeof(header),(size_t)samples*4};
    for(int i=0;i<2;i++) {const char* p=blocks[i];size_t left=sizes[i];while(left){ssize_t n=write(fd,p,left);if(n<0&&errno==EINTR)continue;if(n<=0)return;p+=n;left-=n;}}
}
