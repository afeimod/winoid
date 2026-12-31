/* Resolve the supplied Mesa and all transitive dependencies with the game loader. */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <link.h>
#include <stdio.h>

int main(int argc, char **argv) {
    for (int i=1;i<argc;i++) {
        void *library=dlopen(argv[i],RTLD_NOW|RTLD_LOCAL);
        if(!library){fprintf(stderr,"MESA_LOAD_ERROR=%s: %s\n",argv[i],dlerror());return 1;}
        struct link_map *map=NULL;
        if(dlinfo(library,RTLD_DI_LINKMAP,&map) || !map)return 2;
        printf("MESA_LOAD_OK=%s\n",map->l_name);
    }
    return 0;
}
