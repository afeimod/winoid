/* Optional x64 WineD3D test. Run through the same loader and VirGL socket as WFM. */
#define WIN32_LEAN_AND_MEAN
#define COBJMACROS
#include <windows.h>
#include <d3d9.h>
int _fltused = 0;
static void report(const char *key, const char *value)
{
    DWORD written, length = 0;
    while (key[length]) length++;
    WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), key, length, &written, NULL);
    length = 0;
    while (value[length]) length++;
    WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), value, length, &written, NULL);
    WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), "\n", 1, &written, NULL);
}

void mainCRTStartup(void)
{
    D3DPRESENT_PARAMETERS params = {0};
    IDirect3DDevice9 *device;
    IDirect3DSurface9 *back, *copy;
    D3DLOCKED_RECT locked;
    IDirect3D9 *d3d = Direct3DCreate9(D3D_SDK_VERSION);
    if (!d3d) ExitProcess(1);
    D3DADAPTER_IDENTIFIER9 adapter;
    if (SUCCEEDED(IDirect3D9_GetAdapterIdentifier(d3d, 0, 0, &adapter))) {
        report("WINOID_D3D9_ADAPTER=", adapter.Description);
        report("WINOID_D3D9_DRIVER=", adapter.Driver);
    }
    HWND window = CreateWindowExA(0, "STATIC", "WineD3D", WS_POPUP, 0, 0, 64, 64,
                                  NULL, NULL, NULL, NULL);
    if (!window) ExitProcess(2);
    params.BackBufferWidth = params.BackBufferHeight = 64;
    params.BackBufferFormat = D3DFMT_X8R8G8B8;
    params.BackBufferCount = 1;
    params.SwapEffect = D3DSWAPEFFECT_DISCARD;
    params.Windowed = TRUE;
    params.hDeviceWindow = window;
    if (FAILED(IDirect3D9_CreateDevice(d3d, 0, D3DDEVTYPE_HAL, window,
               D3DCREATE_HARDWARE_VERTEXPROCESSING, &params, &device))) ExitProcess(3);
    if (FAILED(IDirect3DDevice9_Clear(device, 0, NULL, D3DCLEAR_TARGET, 0xff4080bf, 1.f, 0))) ExitProcess(4);
    if (FAILED(IDirect3DDevice9_GetBackBuffer(device, 0, 0, D3DBACKBUFFER_TYPE_MONO, &back))) ExitProcess(5);
    if (FAILED(IDirect3DDevice9_CreateOffscreenPlainSurface(device, 64, 64, params.BackBufferFormat,
               D3DPOOL_SYSTEMMEM, &copy, NULL))) ExitProcess(6);
    if (FAILED(IDirect3DDevice9_GetRenderTargetData(device, back, copy))) ExitProcess(7);
    if (FAILED(IDirect3DSurface9_LockRect(copy, &locked, NULL, D3DLOCK_READONLY))) ExitProcess(8);
    DWORD pixel = *(DWORD *)locked.pBits & 0xffffff;
    IDirect3DSurface9_UnlockRect(copy);
    IDirect3DSurface9_Release(copy);
    IDirect3DSurface9_Release(back);
    IDirect3DDevice9_Release(device);
    IDirect3D9_Release(d3d);
    DestroyWindow(window);
    if (pixel != 0x4080bf) ExitProcess(9);
    DWORD written;
    const char msg[] = "D3D9_PIXEL_OK\n";
    WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), msg, sizeof(msg)-1, &written, NULL);
    ExitProcess(0);
}
