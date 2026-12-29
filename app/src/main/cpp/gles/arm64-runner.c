/* Android terminal entry point for the app's shared glibc environment. */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <limits.h>
#include <sys/stat.h>
static char *join(const char *a,const char *b){char *v=NULL;if(asprintf(&v,"%s/%s",a,b)<0)exit(1);return v;}
static int machine(const char *path){unsigned char elf[20];FILE *f=fopen(path,"rb");if(!f)return 0;size_t n=fread(elf,1,sizeof elf,f);fclose(f);return n==sizeof elf&&!memcmp(elf,"\177ELF",4)?elf[18]|elf[19]<<8:0;}
int main(int argc,char **argv){
    const char *root=getenv("WINOID_ARM64_ROOT"),*base=getenv("WINOID_ARM64_HOME");
    if(!root||!base){fprintf(stderr,"Open the built-in ARM64 environment and prepare it first.\n");return 1;}
    char *loader=join(root,"lib/ld-linux-aarch64.so.1");
    if(access(loader,X_OK)){fprintf(stderr,"Prepare the ARM64 environment in Winoid.\n");return 1;}
    if(argc<2||!strcmp(argv[1],"help")){
        puts("winoid-arm64 shell [shell arguments]\nwinoid-arm64 run /absolute/arm64-linux-program [arguments]\nwinoid-arm64 fex [FEXInterpreter arguments]\nwinoid-arm64 exe /absolute/program.exe [arguments]\nInstall ARM64 FEX in modules/fex and Wine in modules/wine. FEX also needs modules/rootfs-x86_64.");return 0;
    }
    char *program=NULL;int first=2;char *wine=NULL;
    if(!strcmp(argv[1],"shell"))program=join(root,"bin/sh");
    else if(!strcmp(argv[1],"run")&&argc>=3){program=realpath(argv[2],NULL);first=3;}
    else if(!strcmp(argv[1],"fex"))program=join(base,"modules/fex/bin/FEXInterpreter");
    else if(!strcmp(argv[1],"exe")&&argc>=3){
        wine=join(base,"modules/wine/bin/wine");
        int arch=machine(wine);if(arch==183){program=wine;wine=NULL;}else if(arch==62||arch==3)program=join(base,"modules/fex/bin/FEXInterpreter");
        else{fprintf(stderr,"Install a compatible ELF Wine module in modules/wine.\n");return 1;}
    }else{fprintf(stderr,"Unknown command. Use winoid-arm64 help.\n");return 1;}
    if(!program||machine(program)!=183){fprintf(stderr,"The selected runtime must be an ARM64 Linux ELF program.\n");return 1;}
    char *lib=NULL;char *cwd=getcwd(NULL,0);
    if(asprintf(&lib,"%s/lib:%s/modules/fex/lib:%s/modules/wine/lib:%s/modules/lib",root,base,base,base)<0)return 1;
    setenv("HOME",join(base,"home"),1);setenv("TMPDIR",join(base,"tmp"),1);
    setenv("GCONV_PATH",join(root,"lib/gconv"),1);setenv("WINOID_APP_DIR",cwd?cwd:"/",1);
    if(!getenv("DISPLAY"))setenv("DISPLAY",":13",1);
    if(!getenv("PULSE_SERVER"))setenv("PULSE_SERVER","127.0.0.1:4713",1);
    if(!getenv("FEX_ROOTFS"))setenv("FEX_ROOTFS",join(base,"modules/rootfs-x86_64"),1);
    if(!getenv("WINEPREFIX"))setenv("WINEPREFIX",join(base,"home/wine"),1);
    unsetenv("LD_PRELOAD");unsetenv("LD_LIBRARY_PATH");
    char **args=calloc((size_t)argc+10,sizeof(char*));if(!args)return 1;
    int n=0;args[n++]=loader;args[n++]="--inhibit-cache";args[n++]="--library-path";args[n++]=lib;args[n++]=program;
    if(wine)args[n++]=wine;
    for(int i=first;i<argc;i++)args[n++]=argv[i];
    execv(loader,args);perror("ARM64 launch");return 1;
}
