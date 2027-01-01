/* Exercise Wine's actual Windows pixel format, WGL and OpenGL dispatch. */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
int _fltused = 0;

__declspec(dllimport) void WINAPI glClearColor(float, float, float, float);
__declspec(dllimport) void WINAPI glClear(unsigned int);
__declspec(dllimport) const char *WINAPI glGetString(unsigned int);
__declspec(dllimport) void WINAPI glReadPixels(int, int, int, int, unsigned int, unsigned int, void *);
__declspec(dllimport) unsigned int WINAPI glGetError(void);

static void log_text(const char *text)
{
    DWORD written, length = 0;
    while (text[length]) length++;
    WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), text, length, &written, NULL);
}

void mainCRTStartup(void)
{
    PIXELFORMATDESCRIPTOR pfd = {0};
    pfd.nSize = sizeof(pfd);
    pfd.nVersion = 1;
    pfd.dwFlags = PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL | PFD_DOUBLEBUFFER;
    pfd.iPixelType = PFD_TYPE_RGBA;
    pfd.cColorBits = 24;
    HWND window = CreateWindowExA(0, "STATIC", "Wine WGL", WS_POPUP, 0, 0, 32, 32,
                                  NULL, NULL, NULL, NULL);
    if (!window) ExitProcess(1);
    HDC dc = GetDC(window);
    int format = ChoosePixelFormat(dc, &pfd);
    if (!format || !SetPixelFormat(dc, format, &pfd)) ExitProcess(2);
    HGLRC context = wglCreateContext(dc);
    if (!context || !wglMakeCurrent(dc, context)) ExitProcess(3);
    const char *renderer = glGetString(0x1f01); /* GL_RENDERER */
    if (!renderer) ExitProcess(4);
    log_text("WINOID_WGL_RENDERER=");
    log_text(renderer);
    log_text("\n");
    unsigned char pixel[4] = {0};
    glClearColor(.25f, .5f, .75f, 1.f);
    glClear(0x4000); /* GL_COLOR_BUFFER_BIT */
    glReadPixels(0, 0, 1, 1, 0x1908, 0x1401, pixel); /* RGBA, unsigned byte */
    int ok = !glGetError() && pixel[0] >= 62 && pixel[0] <= 66 &&
        pixel[1] >= 126 && pixel[1] <= 130 && pixel[2] >= 189 && pixel[2] <= 193;
    wglMakeCurrent(NULL, NULL);
    wglDeleteContext(context);
    ReleaseDC(window, dc);
    DestroyWindow(window);
    ExitProcess(ok ? 0 : 5);
}
