// Exercise the exact displayfd reader with deliberately fragmented writes.
#define main display_main
#include "display.c"
#undef main
#include <assert.h>

static void check_line(const char *first,const char *last,const char *expected) {
    int fds[2]; char name[12];
    assert(pipe(fds)==0);
    pid_t writer=fork();
    assert(writer>=0);
    if(!writer){
        close(fds[0]);
        assert(write(fds[1],first,strlen(first))==(ssize_t)strlen(first));
        usleep(25000);
        assert(write(fds[1],last,strlen(last))==(ssize_t)strlen(last));
        _exit(0);
    }
    close(fds[1]);
    int ok=read_display(fds[0],name,sizeof name);
    assert(expected ? ok && !strcmp(name,expected) : !ok);
    int status;
    assert(waitpid(writer,&status,0)==writer && status==0);
    close(fds[0]);
}
int main(void) {
    check_line("0","\n",":0");
    check_line("11","3\n",":113");
    check_line("9\n","",":9");
    check_line("1","",NULL);
    check_line("","\n",NULL);
    check_line("1","x\n",NULL);
    check_line("0123456789","12\n",NULL);
    return 0;
}
