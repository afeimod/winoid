/* Preserve a binary-only frame descriptor before Java writes any log messages. */
#include <unistd.h>
#include <stdlib.h>
#include <stdio.h>
#include <fcntl.h>
int main(int argc, char** argv) {
    if (argc < 2) return 2;
    int fd = fcntl(STDOUT_FILENO,F_DUPFD,64);
    if (fd < 0 || dup2(STDERR_FILENO,STDOUT_FILENO)<0) return 3;
    char number[24]; snprintf(number,sizeof(number),"%d",fd);
    setenv("WINOID_FRAME_FD",number,1);
    execv(argv[1],argv+1);
    perror("Minecraft launcher"); return 4;
}
