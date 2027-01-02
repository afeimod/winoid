#define _GNU_SOURCE
#include <X11/Xlib.h>
#include <X11/Xutil.h>
#include <X11/Xatom.h>
#include <X11/keysym.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

extern Bool XDamageQueryExtension(Display *,int *,int *);
extern XID XDamageCreate(Display *,Drawable,int);
extern void XDamageSubtract(Display *,XID,XID,XID);
extern int XTestFakeMotionEvent(Display *,int,int,int,unsigned long);
extern int XTestFakeButtonEvent(Display *,unsigned,Bool,unsigned long);
extern int XTestFakeKeyEvent(Display *,unsigned,Bool,unsigned long);
#ifdef WINOID_BIONIC_DISPLAY
extern void XRRSetScreenSize(Display *,Window,int,int,int,int);
#endif

// MinecraftSharedFrames ABI. States are free, writing, ready and reading.
enum { MAX_W = 2560, MAX_H = 1600, SLOT = MAX_W*MAX_H*4, HEADER = 4096, LENGTH = HEADER + 3*SLOT };
static pid_t server, browser;
static volatile sig_atomic_t stopped;
static Display *d;
static Window root, owner, main_window;
static int width, height, fixed_size;
static int valid_size(int w,int h) { return w>=640 && h>=360 && w<=MAX_W && h<=MAX_H; }
static Atom clipboard, utf8, targets;
static char text[4096];
static void stop(int sig) { (void)sig; stopped=1; }
static void terminate(pid_t pid) {
    if (pid<=0) return;
    kill(pid,SIGTERM);
    for(int i=0;i<40;i++) {
        if(waitpid(pid,NULL,WNOHANG)!=0) return;
        usleep(25000);
    }
    kill(pid,SIGKILL); waitpid(pid,NULL,0);
}
static void cleanup(void) { terminate(browser); terminate(server); }
static long millis(void) {
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC,&ts);
    return ts.tv_sec*1000+ts.tv_nsec/1000000;
}
// Xvfb may write the display number and the newline separately. Keep the
// pipe open until the whole line arrives, with one deadline for all reads.
#ifndef WINOID_BIONIC_DISPLAY
static int read_display(int fd,char *name,size_t capacity) {
    struct pollfd p={fd,POLLIN,0};
    const long deadline=millis()+20000;
    name[0]=':';
    for(size_t used=1;used<capacity && !stopped;){
        long remaining=deadline-millis();
        if(remaining<=0) break;
        int ready=poll(&p,1,(int)remaining);
        if(ready<0 && errno==EINTR) continue;
        if(ready<=0) break;
        ssize_t n=read(fd,name+used,capacity-used);
        if(n<0 && errno==EINTR) continue;
        if(n<=0) break;
        for(ssize_t i=0;i<n;i++,used++){
            if(name[used]=='\n'){name[used]=0;return used>1;}
            if(name[used]<'0' || name[used]>'9') return 0;
        }
    }
    return 0;
}
#endif
static int open_screen(const char *dir,int w,int h) {
#ifdef WINOID_BIONIC_DISPLAY
    (void)dir;
    d=XOpenDisplay(NULL); if(!d) return 0;
    XWindowAttributes attributes;
    if(!XGetWindowAttributes(d,DefaultRootWindow(d),&attributes)) return 0;
    if(attributes.width<w || attributes.height<h){
        int screen_width=attributes.width>w?attributes.width:w;
        int screen_height=attributes.height>h?attributes.height:h;
        XRRSetScreenSize(d,DefaultRootWindow(d),screen_width,screen_height,screen_width*254/960,screen_height*254/960);
        XSync(d,False);
        if(!XGetWindowAttributes(d,DefaultRootWindow(d),&attributes) || attributes.width<w || attributes.height<h) return 0;
    }
#else
    char path[1024],geometry[48],fd[24],name[32];
    if (snprintf(path,sizeof path,"%s/auth",dir)>=(int)sizeof path) return 0;
    // FamilyWild, wildcard display number, unique cookie for this one process group.
    unsigned char auth[]="\xff\xff\0\0\0\0\0\x12" "MIT-MAGIC-COOKIE-1\0\x10";
    unsigned char cookie[16]; int random=open("/dev/urandom",O_RDONLY);
    if(random<0 || read(random,cookie,sizeof cookie)!=sizeof cookie) return 0;
    close(random);
    int file=open(path,O_WRONLY|O_CREAT|O_TRUNC|O_NOFOLLOW,0600);
    if(file<0 || write(file,auth,sizeof auth-1)!=sizeof auth-1 || write(file,cookie,sizeof cookie)!=sizeof cookie) return 0;
    close(file); setenv("XAUTHORITY",path,1);
    int pipefd[2]; if(pipe(pipefd)) return 0;
    snprintf(geometry,sizeof geometry,"%dx%dx24",w,h);
    snprintf(fd,sizeof fd,"%d",pipefd[1]);
    server=fork();
    if(!server){
        close(pipefd[0]); close(0); open("/dev/null",O_RDONLY);
        execl("./arm64/Xvfb","Xvfb","-displayfd",fd,"-nolisten","tcp","-auth",path,
              "-noreset","-screen","0",geometry,"-extension","MIT-SHM",getenv("WINOID_X11_GLX")?"+extension":"-extension","GLX",
              "-xkbdir",getenv("LINBOX_XKB"), (char *)NULL);
        perror("Xvfb"); _exit(127);
    }
    close(pipefd[1]);
    int ready=server>0 && read_display(pipefd[0],name,sizeof name);
    close(pipefd[0]);
    if(!ready) return 0;
    setenv("DISPLAY",name,1);
    d=XOpenDisplay(NULL); if(!d) return 0;
#endif
    root=DefaultRootWindow(d);
    XSelectInput(d,root,SubstructureNotifyMask);
    owner=XCreateSimpleWindow(d,root,0,0,1,1,0,0,0);
    clipboard=XInternAtom(d,"CLIPBOARD",False); utf8=XInternAtom(d,"UTF8_STRING",False);
    targets=XInternAtom(d,"TARGETS",False);
    return 1;
}
static void selection(XSelectionRequestEvent *r) {
    XEvent e={0}; XSelectionEvent *s=&e.xselection;
    s->type=SelectionNotify; s->display=d; s->requestor=r->requestor;
    s->selection=r->selection; s->target=r->target; s->time=r->time;
    Atom prop=r->property ? r->property : r->target;
    if(r->target==targets){
        Atom list[]={targets,utf8,XA_STRING};
        XChangeProperty(d,r->requestor,prop,XA_ATOM,32,PropModeReplace,(unsigned char *)list,3);
        s->property=prop;
    }else if(r->target==utf8 || r->target==XA_STRING){
        XChangeProperty(d,r->requestor,prop,r->target,8,PropModeReplace,(unsigned char *)text,strlen(text));
        s->property=prop;
    }
    XSendEvent(d,r->requestor,False,0,&e); XFlush(d);
}
static void key(KeySym sym,int down) {
    KeyCode code=XKeysymToKeycode(d,sym);
    if(code) XTestFakeKeyEvent(d,code,down,0);
}
static void tap(KeySym sym,int mods) {
    KeySym keys[]={XK_Shift_L,XK_Control_L,XK_Alt_L};
    for(int i=0;i<3;i++) if(mods&(1<<i)) key(keys[i],1);
    key(sym,1); key(sym,0);
    for(int i=2;i>=0;i--) if(mods&(1<<i)) key(keys[i],0);
}
static void input(char *line) {
    int a,b;
    if(!fixed_size && sscanf(line,"R %d %d",&a,&b)==2 && valid_size(a,b)) {
        width=a; height=b;
        if(main_window) XMoveResizeWindow(d,main_window,0,0,width,height);
    }
    else if(sscanf(line,"M %d %d",&a,&b)==2) XTestFakeMotionEvent(d,0,a,b,0);
    else if(sscanf(line,"B %d %d",&a,&b)==2 && a>=1 && a<=7) XTestFakeButtonEvent(d,a,!!b,0);
    else if(sscanf(line,"K %d %d",&a,&b)==2) tap(a,b);
    else if(!strncmp(line,"T ",2)){
        snprintf(text,sizeof text,"%s",line+2);
        XSetSelectionOwner(d,clipboard,owner,CurrentTime); XSync(d,False); tap(XK_v,2);
    }
    XFlush(d);
}
static int publish(uint8_t *base,int slot,int w,int h) {
    _Atomic uint32_t *state=(_Atomic uint32_t *)(base+slot*64);
    uint32_t free=0;
    if(!atomic_compare_exchange_strong(state,&free,1)) return 0;
    XImage *im=XGetImage(d,root,0,0,w,h,AllPlanes,ZPixmap);
    if(!im || im->bits_per_pixel!=32 || im->red_mask!=0xff0000) {
        fprintf(stderr,"Unsupported frame format\n"); exit(70);
    }
    // Do not replace the launch progress panel with a blank root window.
    static int visible;
    if(!visible){
        const uint32_t *row=(const uint32_t *)im->data;
        for(int y=0;y<h && !visible;y+=8){
            const uint32_t *pixels=(const uint32_t *)(im->data+y*im->bytes_per_line);
            for(int x=0;x<w;x+=8) if(pixels[x]!=row[0]){visible=1;break;}
        }
        if(!visible){
            XDestroyImage(im); atomic_store(state,0); return -1;
        }
    }
    // XRGB top-down to RGBA bottom-up for the shared EGL texture.
    uint32_t *out=(uint32_t *)(base+HEADER+slot*SLOT);
    for(int y=h-1;y>=0;y--){
        const uint32_t *src=(const uint32_t *)(im->data+y*im->bytes_per_line);
        for(int x=0;x<w;x++){
            uint32_t c=src[x]; *out++=0xff000000 | ((c&255)<<16) | (c&0xff00) | ((c>>16)&255);
        }
    }
    XDestroyImage(im);
    // Publish dimensions with the pixels. Previously queued slots can still
    // have their old stride while a resize is in flight.
    uint32_t *meta=(uint32_t *)(base+slot*64);
    meta[1]=w; meta[2]=h;
    atomic_store_explicit(state,2,memory_order_release); return 1;
}
int main(int argc,char **argv){
    if(argc<5) return 64;
    width=atoi(argv[2]); height=atoi(argv[3]);
    if(!valid_size(width,height)) return 64;
    int command=4;
    if(!strcmp(argv[command],"--fixed-size")) { fixed_size=1; command++; }
    if(argc<=command) return 64;
    char *path=NULL; if(asprintf(&path,"%s/frames",argv[1])<0) return 1;
    int fd=open(path,O_RDWR|O_NOFOLLOW); struct stat st;
    if(fd<0 || fstat(fd,&st) || st.st_size!=LENGTH) { fprintf(stderr,"Invalid shared frames file\n"); return 65; }
    uint8_t *base=mmap(NULL,LENGTH,PROT_READ|PROT_WRITE,MAP_SHARED,fd,0); close(fd);
    if(base==MAP_FAILED) { perror("frames mmap"); return 1; }
    atexit(cleanup); signal(SIGINT,stop); signal(SIGTERM,stop);
    // A fixed-size guest (Wine) must see the same desktop that is captured.
    // Adaptive guests keep extra framebuffer space for later R commands.
    if(!open_screen(argv[1],fixed_size?width:MAX_W,fixed_size?height:MAX_H)) { fprintf(stderr,"Private framebuffer startup failed\n"); return 69; }
    int event,error,opcode;
#ifdef WINOID_BIONIC_DISPLAY
    (void)opcode;
    if(!XDamageQueryExtension(d,&event,&error)) return 69;
#else
    if(XQueryExtension(d,"MIT-SHM",&opcode,&event,&error) || !XDamageQueryExtension(d,&event,&error)) return 69;
#endif
    XID damage=XDamageCreate(d,root,3); // XDamageReportNonEmpty
    XSync(d,False);
#ifdef WINOID_BIONIC_DISPLAY
    fprintf(stderr,"LINBOX_DISPLAY=native-texture %dx%d XGetImage\n",width,height);
#else
    fprintf(stderr,"LINBOX_DISPLAY=native-texture %dx%d MIT-SHM=off\n",width,height);
#endif
    browser=fork();
    if(!browser){
        close(ConnectionNumber(d)); close(0); open("/dev/null",O_RDONLY);
        execv(argv[command],argv+command); perror("display child"); _exit(127);
    }
    if(browser<0) return 1;
    int dirty=0,slot=0,used=0; char line[4096]; long next=0,last_capture=0;
    // Some Wine GL/Vulkan presentation paths do not damage the root drawable.
    // Keep event-driven capture, with a bounded 10 Hz refresh when events stop.
    int wine_capture=getenv("WINOID_WINE_CAPTURE")!=NULL;
    if(wine_capture) fprintf(stderr,"LINBOX_CAPTURE=xdamage+heartbeat\n");
    struct pollfd fds[]={{ConnectionNumber(d),POLLIN,0},{0,POLLIN,0}};
    while(!stopped){
        int status;
        if(waitpid(browser,&status,WNOHANG)==browser){
            browser=0;return WIFEXITED(status)?WEXITSTATUS(status):128+WTERMSIG(status);
        }
        while(XPending(d)){
            XEvent e; XNextEvent(d,&e);
            if(e.type==event) dirty=1;
            // Only resize the main top-level window, never menus or tooltips.
            if(e.type==MapNotify && !main_window && !e.xmap.override_redirect){
                XWindowAttributes attr;
                if(XGetWindowAttributes(d,e.xmap.window,&attr) && attr.width>=640 && attr.height>=360){
                    main_window=e.xmap.window;
                    XMoveResizeWindow(d,main_window,0,0,width,height);
                    XSetInputFocus(d,main_window,RevertToParent,CurrentTime);
                }
            }
            if(e.type==DestroyNotify && e.xdestroywindow.window==main_window) main_window=None;
            if(e.type==SelectionRequest) selection(&e.xselectionrequest);
        }
        long now=millis();
        if((dirty || (wine_capture && now-last_capture>=100)) && now>=next){
            XDamageSubtract(d,damage,None,None);
            int sent=publish(base,slot,width,height);
            if(sent>0) slot=(slot+1)%3;
            if(sent) dirty=0;
            last_capture=now;
            next=now+16;
        }
        if(XPending(d)) continue;
        int timeout=dirty? (int)(next-now):wine_capture?100:150;
        if(timeout<0) timeout=0;
        if(poll(fds,2,timeout)<0 && errno!=EINTR) break;
        if(fds[1].revents & (POLLIN|POLLHUP)){
            char buf[4096]; int n=read(0,buf,sizeof buf);
            if(n<=0) break;
            for(int i=0;i<n;i++){
                if(buf[i]=='\n'){line[used]=0; input(line); used=0;}
                else if(used<(int)sizeof line-1) line[used++]=buf[i];
            }
        }
    }
    return 0;
}
