/* Keep the failing instruction and its ELF mapping in the child log even when
 * Android's tombstone is inaccessible. The handler uses async-signal-safe I/O. */
#include <signal.h>
#include <stdint.h>
#include <fcntl.h>
#include <ucontext.h>

static struct sigaction winoid_previous_signals[NSIG];
static void winoid_crash_write(const char *p, size_t n) {
    while (n) { ssize_t written=write(STDERR_FILENO,p,n); if(written<=0) return; p+=written; n-=written; }
}
#define CRASH_LITERAL(s) winoid_crash_write(s,sizeof(s)-1)
static void winoid_crash_hex(uintptr_t number) {
    const char digits[]="0123456789abcdef"; char text[2+sizeof(number)*2+1];
    text[0]='0';text[1]='x';
    for(size_t i=0;i<sizeof(number)*2;i++) text[2+i]=digits[(number>>((sizeof(number)*2-i-1)*4))&15];
    text[sizeof(text)-1]='\n';winoid_crash_write(text,sizeof(text));
}
static uintptr_t winoid_crash_address(const char **p) {
    uintptr_t value=0;
    for(;;(*p)++) {
        char c=**p;unsigned digit=c>='0'&&c<='9'?(unsigned)(c-'0'):c>='a'&&c<='f'?(unsigned)(c-'a'+10):16;
        if(digit==16)return value;
        value=(value<<4)|digit;
    }
}
static void winoid_crash_map(uintptr_t pc) {
    if(!pc)return;
    int fd=open("/proc/self/maps",O_RDONLY|O_CLOEXEC);if(fd<0)return;
    char buffer[4096],line[1024];size_t used=0;ssize_t n;
    while((n=read(fd,buffer,sizeof(buffer)))>0) for(ssize_t i=0;i<n;i++) {
        if(buffer[i]!='\n') { if(used<sizeof(line)-1)line[used++]=buffer[i];continue; }
        line[used]=0;const char *p=line;uintptr_t start=winoid_crash_address(&p);
        if(*p=='-') { p++;uintptr_t end=winoid_crash_address(&p);
            if(start<=pc && pc<end) {
                CRASH_LITERAL("WINOID_GPU_CRASH_MAP=");winoid_crash_write(line,used);CRASH_LITERAL("\n");
                // The map's file offset is retained above for symbolization.
                CRASH_LITERAL("WINOID_GPU_CRASH_MAP_DELTA=");winoid_crash_hex(pc-start);
            }
        }
        used=0;
    }
    close(fd);
}
static void winoid_crash_handler(int number,siginfo_t *info,void *data) {
    CRASH_LITERAL("WINOID_GPU_ERROR=native_signal\nWINOID_GPU_CRASH_SIGNAL=");winoid_crash_hex((uintptr_t)number);
    CRASH_LITERAL("WINOID_GPU_CRASH_ADDRESS=");winoid_crash_hex((uintptr_t)info->si_addr);
    uintptr_t pc=0,lr=0;
#if defined(__aarch64__)
    ucontext_t *context=data;pc=context->uc_mcontext.pc;lr=context->uc_mcontext.regs[30];
#else
    (void)data;
#endif
    CRASH_LITERAL("WINOID_GPU_CRASH_PC=");winoid_crash_hex(pc);winoid_crash_map(pc);
    CRASH_LITERAL("WINOID_GPU_CRASH_LR=");winoid_crash_hex(lr);winoid_crash_map(lr);
    // Preserve Android's existing crash handler and the signal exit status.
    sigaction(number,&winoid_previous_signals[number],NULL);raise(number);
}
static void winoid_crash_install(void) {
    const int signals[]={SIGSEGV,SIGABRT,SIGBUS,SIGILL,SIGFPE};
    struct sigaction action={0};action.sa_sigaction=winoid_crash_handler;action.sa_flags=SA_SIGINFO;sigemptyset(&action.sa_mask);
    for(size_t i=0;i<sizeof(signals)/sizeof(signals[0]);i++)sigaction(signals[i],&action,&winoid_previous_signals[signals[i]]);
}
