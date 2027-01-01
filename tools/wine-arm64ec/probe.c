__declspec(dllimport) void * __stdcall GetStdHandle(unsigned int);
__declspec(dllimport) int __stdcall WriteFile(void *, const void *, unsigned int, unsigned int *, void *);
__declspec(dllimport) void __stdcall ExitProcess(unsigned int);
void mainCRTStartup(void) {
#ifdef _M_ARM64EC
    const char message[] = "ARM64EC_PE_OK\r\n";
#elif defined(_M_IX86)
    const char message[] = "I386_PE_OK\r\n";
#else
    const char message[] = "X64_PE_OK\r\n";
#endif
    unsigned int n;
    int ok = WriteFile(GetStdHandle(-11),message,sizeof(message)-1,&n,0);
    ExitProcess(ok && n == sizeof(message)-1 ? 0 : 1);
}
#ifdef _M_ARM64EC
extern const char __chpe_metadata[];
const struct {
    unsigned int size;
    unsigned char reserved[196];
    const void *metadata;
    unsigned char tail[112];
} _load_config_used = {320, {0}, __chpe_metadata, {0}};
#endif
