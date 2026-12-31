/* llvmpipe uses LLVM's CPU model without OS feature filtering on AArch64.
 * A generic baseline avoids emitting SVE on Android kernels that disable SVE.
 * StringRef is two machine words; this mirrors LLVM 20's public ABI. */
#include <stddef.h>
struct StringRef { const char* data; size_t length; };
struct StringRef cpuName(void) __asm__("_ZN4llvm3sys14getHostCPUNameEv");
struct StringRef cpuName(void) { return (struct StringRef){"generic",7}; }
