/* Android toybox does not consistently ship flock. Operate on the shell's
 * inherited fd, retaining the lock until that shell closes its fd. */
#include <sys/file.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
int main(int argc, char **argv) {
    if (argc != 3 || (strcmp(argv[1], "-n") && strcmp(argv[1], "-u"))) return 2;
    char *end;
    long fd = strtol(argv[2], &end, 10);
    if (*end || fd < 0 || fd > 1024) return 2;
    int operation = !strcmp(argv[1], "-u") ? LOCK_UN : LOCK_EX | LOCK_NB;
    if (!flock((int)fd, operation)) return 0;
    if (errno != EWOULDBLOCK) perror("Wine flock");
    return 1;
}
