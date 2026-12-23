/* Winoid binary-safe Termux relocation. Derived from Linbox reprefix (see licenses).
 * File bytes: data/data/com.termux -> data/data/com.winoid, SAME LENGTH.
 * Directory names: com.termux -> com.winoid, regular filesystem rename.
 * Never substitute a shorter bare package name inside an ELF file.
 */
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <dirent.h>
#include <limits.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/mman.h>
#include <sys/stat.h>
#ifndef LINBOX_PREFIX
#define LINBOX_PREFIX "/data/data/com.winoid/files/usr"
#endif
static const char *old_paths[] = {"data/data/com.termux", "data/data/com.linbox"};
static const char new_path[] = "data/data/com.winoid";
_Static_assert(sizeof("data/data/com.termux") == sizeof(new_path), "ELF relocation must retain byte lengths");
static size_t changes, hits, errors;
static size_t replace_bytes(char *buf, size_t n, int verify) {
    size_t count = 0, len = sizeof(new_path)-1;
    for (size_t p=0;p<2;p++) for (size_t i=0;i+len<=n;) {
        if (!memcmp(buf+i,old_paths[p],len)) {
            if (!verify) memcpy(buf+i,new_path,len);
            count++; i+=len;
        } else i++;
    }
    return count;
}
static void fail(const char *path) { fprintf(stderr,"winoid-reprefix: %s: %s\n",path,strerror(errno)); errors++; }
static void patch_file(const char *path,int verify) {
    struct stat st;
    if (lstat(path,&st)) { fail(path); return; }
    if (!S_ISREG(st.st_mode) || st.st_size==0) return;
    int fd=open(path,(verify?O_RDONLY:O_RDWR)|O_CLOEXEC), restore=0;
    if (fd<0 && !verify && errno==EACCES && !chmod(path,(st.st_mode&07777)|S_IWUSR)) {
        fd=open(path,O_RDWR|O_CLOEXEC); restore=1;
    }
    if (fd<0) { fail(path); return; }
    void *map=mmap(NULL,st.st_size,verify?PROT_READ:(PROT_READ|PROT_WRITE),verify?MAP_PRIVATE:MAP_SHARED,fd,0);
    close(fd);
    if (map==MAP_FAILED) { fail(path); goto done; }
    size_t n=replace_bytes(map,st.st_size,verify);
    if (verify) hits+=n; else if(n) { changes++; if(msync(map,st.st_size,MS_SYNC)) fail(path); }
    munmap(map,st.st_size);
    done: if(restore && chmod(path,st.st_mode&07777)) fail(path);
}
static int old_basename(const char *name) { return !strcmp(name,"com.termux") || !strcmp(name,"com.linbox"); }
static void walk(const char *path,int verify) {
    struct stat st;
    if(lstat(path,&st)) { fail(path); return; }
    if(S_ISDIR(st.st_mode)) {
        DIR *dir=opendir(path); if(!dir) { fail(path);return; }
        struct dirent *e;
        while((e=readdir(dir))) {
            if(!strcmp(e->d_name,".") || !strcmp(e->d_name,".."))continue;
            char sub[PATH_MAX];
            if(snprintf(sub,sizeof(sub),"%s/%s",path,e->d_name)>=(int)sizeof(sub)){errno=ENAMETOOLONG;fail(path);continue;}
            walk(sub,verify);
        }
        closedir(dir);
    } else if(S_ISLNK(st.st_mode)) {
        char target[PATH_MAX]; ssize_t n=readlink(path,target,sizeof(target)-1);
        if(n<0){fail(path);return;} target[n]=0;
        size_t count=replace_bytes(target,n,verify);
        if(verify)hits+=count; else if(count) {
            char temp[PATH_MAX];
            if(snprintf(temp,sizeof(temp),"%s.winoidtmp",path)>=(int)sizeof(temp)){errno=ENAMETOOLONG;fail(path);return;}
            unlink(temp);
            if(symlink(target,temp) || rename(temp,path)){fail(path);unlink(temp);} else changes++;
        }
    } else if(S_ISREG(st.st_mode))patch_file(path,verify);
    const char *base=strrchr(path,'/'); base=base?base+1:path;
    if(old_basename(base)) {
        if(verify){hits++;return;}
        char target[PATH_MAX];
        snprintf(target,sizeof(target),"%.*scom.winoid",(int)(base-path),path);
        if(rename(path,target))fail(path); else changes++;
    }
}
static void process_database(int full) {
    (void)full; /* Safety first: process all registered files; same interface as Linbox. */
    const char *info=LINBOX_PREFIX "/var/lib/dpkg/info";
    DIR *dir=opendir(info);if(!dir){fail(info);return;}
    struct dirent *e;
    while((e=readdir(dir))) {
        size_t n=strlen(e->d_name);if(n<5 || strcmp(e->d_name+n-5,".list"))continue;
        char path[PATH_MAX];snprintf(path,sizeof(path),"%s/%s",info,e->d_name);
        FILE *f=fopen(path,"r");if(!f){fail(path);continue;}
        char *line=NULL;size_t cap=0;ssize_t len;
        while((len=getline(&line,&cap,f))>0){
            while(len && (line[len-1]=='\r'||line[len-1]=='\n'))line[--len]=0;
            replace_bytes(line,len,0);
            if(line[0]!='/')continue;
            struct stat st;
            if(!lstat(line,&st)) {
                if(S_ISREG(st.st_mode)) patch_file(line,0);
                else if(S_ISLNK(st.st_mode)) walk(line,0);
            } /* dpkg lists include / and directories: NEVER recurse through those. */
        }
        free(line);fclose(f);patch_file(path,0);
    }
    closedir(dir);
    struct stat st;if(!lstat(LINBOX_PREFIX "/var/lib/dpkg/status",&st))patch_file(LINBOX_PREFIX "/var/lib/dpkg/status",0);
}
int main(int argc,char **argv) {
    int quiet=0,verify=0,full=0;const char *tree=NULL,*file=NULL;
    for(int i=1;i<argc;i++) {
        if(!strcmp(argv[i],"--version")){puts("winoid-reprefix v1 (equal-length full paths, extras 1001)");return 0;}
        else if(!strcmp(argv[i],"--quiet"))quiet=1;
        else if(!strcmp(argv[i],"--full"))full=1;
        else if(!strcmp(argv[i],"--tree")&&i+1<argc)tree=argv[++i];
        else if(!strcmp(argv[i],"--verify")&&i+1<argc){tree=argv[++i];verify=1;}
        else if(!strcmp(argv[i],"--file")&&i+1<argc)file=argv[++i];
        else {fprintf(stderr,"winoid-reprefix: invalid argument: %s\n",argv[i]);return 2;}
    }
    if(tree){walk(tree,verify);printf("%zu\n",verify?hits:changes);}
    else if(file)patch_file(file,0);
    else process_database(full);
    if(!quiet&&!tree)fprintf(stderr,"winoid-reprefix: %zu files changed, %zu errors\n",changes,errors);
    return errors?1:0;
}
