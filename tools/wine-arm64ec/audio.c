/* Silent PCM probe: validate the game's 32-bit WinMM audio route. */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <mmsystem.h>
static char silence[19200];
void mainCRTStartup(void)
{
    WAVEFORMATEX format = {WAVE_FORMAT_PCM, 2, 48000, 192000, 4, 16, 0};
    WAVEHDR header = {0};
    HWAVEOUT device;
    DWORD written;
    if (!waveOutGetNumDevs()) ExitProcess(1);
    if (waveOutOpen(&device, WAVE_MAPPER, &format, 0, 0, CALLBACK_NULL)) ExitProcess(2);
    header.lpData = silence;
    header.dwBufferLength = sizeof(silence);
    if (waveOutPrepareHeader(device, &header, sizeof(header))) ExitProcess(3);
    if (waveOutWrite(device, &header, sizeof(header))) ExitProcess(4);
    for (unsigned int i = 0; i < 500 && !(header.dwFlags & WHDR_DONE); ++i) Sleep(10);
    if (!(header.dwFlags & WHDR_DONE)) ExitProcess(5);
    waveOutUnprepareHeader(device, &header, sizeof(header));
    waveOutClose(device);
    WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), "WINOID_WAVEOUT=passed\n", 22, &written, 0);
    ExitProcess(0);
}
