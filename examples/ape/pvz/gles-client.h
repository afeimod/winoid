/* Linux/glibc client for the Android GLES2 renderer. */
#include <sys/socket.h>
#include <sys/un.h>
#include <poll.h>
#include "../../../app/src/main/cpp/gles/opcodes.h"
static int gpu_fd=-1;
static int unpack_alignment=4;
static void wire_fail(void){fprintf(stderr,"Native GLES protocol failure\n");_exit(73);}
#include "../../../app/src/main/cpp/gles/wire-common.h"
static unsigned char *wire_data;
static size_t wire_used,wire_capacity;
static void wire_flush(void){
    size_t offset=0;
    while(offset<wire_used){
        ssize_t n=send(gpu_fd,wire_data+offset,wire_used-offset,MSG_NOSIGNAL);
        if(n<0&&errno==EINTR)continue;
        if(n<=0)wire_fail();
        offset+=(size_t)n;
    }
    wire_used=0;
}
static void wire_blob(const void *data,size_t n){if(n){memcpy(wire_data+wire_used,data,n);wire_used+=n;}}
static void wire_uint32_t(uint32_t value){wire_blob(&value,4);}
static void wire_uint64_t(uint64_t value){wire_blob(&value,8);}
static void wire_float(float value){wire_blob(&value,4);}
static void wire_begin(uint32_t code,size_t size){
    if(size>WIRE_MAX)wire_fail();
    if(wire_used+size+8>wire_capacity){
        wire_flush();wire_capacity=(size+8)>262144?(size+8):262144;
        void *next=realloc(wire_data,wire_capacity);if(!next)wire_fail();wire_data=next;
    }
    wire_uint32_t(code);wire_uint32_t((uint32_t)size);
}
static void wire_read(void *data,size_t size){
    while(size){ssize_t n=recv(gpu_fd,data,size,0);if(n<0&&errno==EINTR)continue;if(n<=0)wire_fail();data=(char*)data+n;size-=(size_t)n;}
}
static uint32_t wire_reply(void *data,size_t maximum){
    uint32_t n;wire_read(&n,4);if(n>maximum)wire_fail();if(n)wire_read(data,n);return n;
}
#include "gles-client.inc"
static void gpu_connect(const char *name){
    if(!name||!name[0]||strlen(name)>100)wire_fail();
    gpu_fd=socket(AF_UNIX,SOCK_STREAM|SOCK_CLOEXEC,0);if(gpu_fd<0)wire_fail();
    struct sockaddr_un address={.sun_family=AF_UNIX};size_t length=strlen(name);
    if(name[0]=='@')memcpy(address.sun_path+1,name+1,length-1);else memcpy(address.sun_path,name,length+1);
    socklen_t size=offsetof(struct sockaddr_un,sun_path)+(name[0]=='@'?length:length+1);
    if(connect(gpu_fd,(struct sockaddr*)&address,size)){perror("Native GLES connect");wire_fail();}
    struct timeval timeout={.tv_sec=15};setsockopt(gpu_fd,SOL_SOCKET,SO_RCVTIMEO,&timeout,sizeof timeout);setsockopt(gpu_fd,SOL_SOCKET,SO_SNDTIMEO,&timeout,sizeof timeout);
}
static void gpu_swap(void){wire_begin(OP_SWAP,0);wire_flush();uint32_t ack=0;wire_reply(&ack,4);if(ack!=1)wire_fail();}
