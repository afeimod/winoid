/* Exercise the i386 -> WoW64 -> translator thread suspension ABI. */
#define IMPORT __declspec(dllimport)
IMPORT void * __stdcall CreateThread(void *, unsigned int, unsigned int (__stdcall *)(void *), void *, unsigned int, unsigned int *);
IMPORT void __stdcall Sleep(unsigned int);
IMPORT unsigned int __stdcall SuspendThread(void *);
IMPORT unsigned int __stdcall ResumeThread(void *);
IMPORT unsigned int __stdcall WaitForSingleObject(void *, unsigned int);
IMPORT int __stdcall CloseHandle(void *);
IMPORT void * __stdcall GetStdHandle(unsigned int);
IMPORT int __stdcall WriteFile(void *, const void *, unsigned int, unsigned int *, void *);
IMPORT void __stdcall ExitProcess(unsigned int);
static volatile unsigned int ticks, done;
static unsigned int __stdcall worker(void *unused)
{
    while (!done) { ++ticks; Sleep(1); }
    return 0;
}
void mainCRTStartup(void)
{
    const char message[] = "THREAD_SUSPEND_OK\r\n";
    unsigned int before, written, attempt;
    void *thread = CreateThread(0, 0, worker, 0, 0, 0);
    if (!thread) ExitProcess(1);
    for (attempt = 0; !ticks && attempt < 500; ++attempt) Sleep(10);
    if (!ticks || SuspendThread(thread) != 0) ExitProcess(2);
    before = ticks; Sleep(100);
    if (ticks != before) ExitProcess(3);
    if (ResumeThread(thread) != 1) ExitProcess(4);
    for (attempt = 0; ticks == before && attempt < 500; ++attempt) Sleep(10);
    if (ticks == before) ExitProcess(5);
    done = 1;
    if (WaitForSingleObject(thread, 5000) != 0) ExitProcess(6);
    CloseHandle(thread);
    WriteFile(GetStdHandle(-11), message, sizeof(message) - 1, &written, 0);
    ExitProcess(written == sizeof(message) - 1 ? 0 : 7);
}
