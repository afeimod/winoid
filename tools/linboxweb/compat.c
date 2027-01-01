extern char *getenv(const char *);
extern int strcmp(const char *,const char *);
extern int strncmp(const char *,const char *,unsigned);
extern int execve(const char *,char *const *,char *const *);
extern char **environ;
extern void *dlsym(void *, const char *);
int execvp(const char *name,char *const argv[]){
    const char *helper=getenv("LINBOX_CHILD");
    if (helper && !strcmp(name,"/proc/self/exe")) {
        char *env[256]; int j=0;
        for(int i=0;environ[i];i++) {
            if (!strncmp(environ[i],"LD_PRELOAD=",11) || !strncmp(environ[i],"LD_LIBRARY_PATH=",16))continue;
            if (j==255)return -1;
            env[j++]=environ[i];
        }
        env[j]=0;
        return execve(helper,argv,env);
    }
    int (*real)(const char*,char *const *)=dlsym((void*)-1,"execvp");
    return real(name,argv);
}
int sigaction(int sig,const void* act,void* previous) {
    int (*real)(int,const void*,void*)=dlsym((void*)-1,"sigaction");
    return real(sig,sig==17?(void*)0:act,previous);
}
struct arm_stat64 { unsigned long long dev; unsigned pad,ino,mode,nlink; };
int __fxstatat64(int ver,int fd,const char *name,struct arm_stat64 *st,int flags){
    int (*real)(int,int,const char*,struct arm_stat64*,int)=dlsym((void*)-1,"__fxstatat64");
    int rc=real(ver,fd,name,st,flags);
    if (!rc && getenv("LINBOX_PPAPI") && !strcmp(name,"self/task/") && st->nlink==4) st->nlink--;
    return rc;
}

/* QEMU's 32-bit guest cannot represent Android PRoot's 64-bit SysV mappings.
 * Return ENOSYS, matching the no-SysV environment where Chromium uses sockets. */
extern int *__errno_location(void);
int shmget(int key,unsigned size,int flags) {
    (void)key; (void)size; (void)flags;
    *__errno_location()=38; return -1;
}
void *shmat(int id,const void *address,int flags) {
    (void)id; (void)address; (void)flags;
    *__errno_location()=38; return (void *)-1;
}
