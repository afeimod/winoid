/* Check the same WoW64 Vulkan surface path as a 32-bit DXVK application. */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <wine/vulkan.h>

static VkPhysicalDevice devices[16];
static VkQueueFamilyProperties queues[64];
static VkPhysicalDeviceProperties props;

static void log_text(const char *text)
{
    DWORD written, length = 0;
    while (text[length]) ++length;
    WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), text, length, &written, NULL);
}

void mainCRTStartup(void)
{
    const char *extensions[] = {"VK_KHR_surface", "VK_KHR_win32_surface"};
    VkApplicationInfo app = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_3};
    VkInstanceCreateInfo info = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app,
        .enabledExtensionCount = 2, .ppEnabledExtensionNames = extensions};
    VkWin32SurfaceCreateInfoKHR window = {.sType = VK_STRUCTURE_TYPE_WIN32_SURFACE_CREATE_INFO_KHR};
    VkInstance instance;
    VkSurfaceKHR surface;
    uint32_t count = 16;
    int status = 4;
    if (vkCreateInstance(&info, NULL, &instance) != VK_SUCCESS) ExitProcess(1);
    if (vkEnumeratePhysicalDevices(instance, &count, devices) < 0 || !count) ExitProcess(2);
    window.hwnd = CreateWindowExA(0, "STATIC", "Wine Vulkan", WS_POPUP, 0, 0, 32, 32, NULL, NULL, NULL, NULL);
    if (!window.hwnd || vkCreateWin32SurfaceKHR(instance, &window, NULL, &surface) != VK_SUCCESS) ExitProcess(3);
    for (uint32_t i = 0; i < count && status; ++i) {
        uint32_t n = 64;
        vkGetPhysicalDeviceQueueFamilyProperties(devices[i], &n, queues);
        vkGetPhysicalDeviceProperties(devices[i], &props);
        log_text("WINOID_VULKAN_DEVICE="); log_text(props.deviceName); log_text("\n");
        for (uint32_t j = 0; j < n; ++j) {
            VkBool32 supported;
            uint32_t formats = 0;
            if ((queues[j].queueFlags & VK_QUEUE_GRAPHICS_BIT) &&
                vkGetPhysicalDeviceSurfaceSupportKHR(devices[i], j, surface, &supported) == VK_SUCCESS && supported &&
                vkGetPhysicalDeviceSurfaceFormatsKHR(devices[i], surface, &formats, NULL) == VK_SUCCESS && formats) {
                status = 0;
                break;
            }
        }
    }
    vkDestroySurfaceKHR(instance, surface, NULL);
    DestroyWindow(window.hwnd);
    vkDestroyInstance(instance, NULL);
    ExitProcess(status);
}
