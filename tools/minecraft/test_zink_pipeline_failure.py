#!/usr/bin/env python3
"""Test actual patched Zink on software Vulkan with injected pipeline failures.

Run build_host_zink.py first. This does not establish phone-driver compatibility.
"""
import json
import os
from pathlib import Path
import signal
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / 'build/minecraft-zink-host'
LIB = BASE / 'native/src/gallium/targets/osmesa'
SOURCE = BASE / 'source/mesa-24.3.4'

SHIM = r'''
#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
static PFN_vkGetInstanceProcAddr gipa;
static PFN_vkGetDeviceProcAddr gdpa;
static PFN_vkCreateGraphicsPipelines create;
static PFN_vkEnumerateDeviceExtensionProperties enumerate;
static unsigned calls;
static VkGraphicsPipelineCreateInfo original;
static void init(void) {
    if(gipa)return;
    void *lib=dlopen("/usr/lib/aarch64-linux-gnu/libvulkan.so.1",RTLD_NOW|RTLD_LOCAL);
    if(!lib){fprintf(stderr,"%s\n",dlerror());exit(90);}
    gipa=dlsym(lib,"vkGetInstanceProcAddr");gdpa=dlsym(lib,"vkGetDeviceProcAddr");
}
static VkResult VKAPI_CALL extensions(VkPhysicalDevice device,const char *layer,
                                      uint32_t *count,VkExtensionProperties *out) {
    uint32_t n=0;
    VkResult result=enumerate(device,layer,&n,NULL);
    if(result!=VK_SUCCESS)return result;
    VkExtensionProperties *all=calloc(n,sizeof(*all));
    if(!all)exit(91);
    result=enumerate(device,layer,&n,all);
    if(result!=VK_SUCCESS){free(all);return result;}
    uint32_t kept=0,capacity=out?*count:0;
    for(uint32_t i=0;i<n;i++) {
        if(!strcmp(all[i].extensionName,"VK_EXT_graphics_pipeline_library") ||
           !strcmp(all[i].extensionName,"VK_EXT_shader_object"))continue;
        if(out && kept<capacity)out[kept]=all[i];
        kept++;
    }
    free(all);*count=out && kept>capacity?capacity:kept;
    return out && kept>capacity?VK_INCOMPLETE:VK_SUCCESS;
}
static VkResult VKAPI_CALL pipelines(VkDevice device,VkPipelineCache cache,uint32_t count,
    const VkGraphicsPipelineCreateInfo *info,const VkAllocationCallbacks *alloc,VkPipeline *out) {
    if(!getenv("WINOID_TEST_ARMED"))return create(device,cache,count,info,alloc,out);
    if(count!=1)exit(92);
    calls++;
    fprintf(stderr,"FIXTURE_PIPELINE_CALL=%u flags=0x%x\n",calls,info->flags);
    const char *mode=getenv("WINOID_TEST_PIPELINE_MODE");
    if(!strcmp(mode,"success"))return create(device,cache,count,info,alloc,out);
    if(calls==1) {
        if(info->flags & VK_PIPELINE_CREATE_DISABLE_OPTIMIZATION_BIT)exit(93);
        original=*info;
    } else if(calls==2) {
        VkGraphicsPipelineCreateInfo compared=*info;
        compared.flags=original.flags;
        if(!(info->flags & VK_PIPELINE_CREATE_DISABLE_OPTIMIZATION_BIT) ||
           memcmp(&original,&compared,sizeof(original)))exit(94);
        fprintf(stderr,"FIXTURE_RETRY_SAME_PIPELINE_STATE\n");
        if(!strcmp(mode,"unknown-once"))return create(device,cache,count,info,alloc,out);
    } else exit(95);
    *out=VK_NULL_HANDLE;
    return !strcmp(mode,"device-lost")?VK_ERROR_DEVICE_LOST:VK_ERROR_UNKNOWN;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetDeviceProcAddr(VkDevice device,const char *name) {
    init();
    PFN_vkVoidFunction result=gdpa(device,name);
    if(!strcmp(name,"vkCreateGraphicsPipelines")) {
        create=(PFN_vkCreateGraphicsPipelines)result;
        return (PFN_vkVoidFunction)pipelines;
    }
    return result;
}
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance instance,const char *name) {
    init();
    if(!strcmp(name,"vkGetDeviceProcAddr"))return (PFN_vkVoidFunction)vkGetDeviceProcAddr;
    PFN_vkVoidFunction result=gipa(instance,name);
    if(!strcmp(name,"vkEnumerateDeviceExtensionProperties")) {
        enumerate=(PFN_vkEnumerateDeviceExtensionProperties)result;
        return (PFN_vkVoidFunction)extensions;
    }
    return result;
}
'''

PROBE = r'''
#define GL_GLEXT_PROTOTYPES
#include <GL/osmesa.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/resource.h>
static GLuint shader(GLenum type,const char *source) {
    GLuint result=glCreateShader(type);GLint ok;
    glShaderSource(result,1,&source,NULL);glCompileShader(result);
    glGetShaderiv(result,GL_COMPILE_STATUS,&ok);
    if(!ok){char log[4096];glGetShaderInfoLog(result,sizeof(log),NULL,log);fputs(log,stderr);exit(10);}
    return result;
}
int main(void) {
    const struct rlimit limit={0,0};setrlimit(RLIMIT_CORE,&limit);
    const int attributes[]={OSMESA_FORMAT,OSMESA_RGBA,OSMESA_PROFILE,OSMESA_CORE_PROFILE,
        OSMESA_CONTEXT_MAJOR_VERSION,3,OSMESA_CONTEXT_MINOR_VERSION,3,0};
    OSMesaContext context=OSMesaCreateContextAttribs(attributes,NULL);
    unsigned char pixels[32*32*4];
    if(!context || !OSMesaMakeCurrent(context,pixels,GL_UNSIGNED_BYTE,32,32))return 1;
    GLuint program=glCreateProgram();
    glAttachShader(program,shader(GL_VERTEX_SHADER,
        "#version 330 core\nvoid main(){vec2 p[3]=vec2[3](vec2(-1,-1),vec2(3,-1),vec2(-1,3));gl_Position=vec4(p[gl_VertexID],0,1);}"));
    glAttachShader(program,shader(GL_FRAGMENT_SHADER,
        "#version 330 core\nuniform vec4 color;out vec4 result;void main(){result=color;}"));
    glLinkProgram(program);GLint ok;glGetProgramiv(program,GL_LINK_STATUS,&ok);if(!ok)return 2;
    glUseProgram(program);GLuint vao;glGenVertexArrays(1,&vao);glBindVertexArray(vao);
    GLint color=glGetUniformLocation(program,"color");
    setenv("WINOID_TEST_ARMED","1",1);
    for(int frame=0;frame<2;frame++) {
        glUniform4f(color,frame?1:0,frame?0:1,0,1);
        glDrawArrays(GL_TRIANGLES,0,3);glFinish();
        unsigned char pixel[4];glReadPixels(16,16,1,1,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
        if(glGetError() || pixel[0]!=(frame?255:0) || pixel[1]!=(frame?0:255) || pixel[2]!=0 || pixel[3]!=255)return 3;
        printf("PIPELINE_FRAME_%d_PIXEL=%u,%u,%u,%u\n",frame,pixel[0],pixel[1],pixel[2],pixel[3]);
    }
    OSMesaDestroyContext(context);puts("PIPELINE_DRAW_PASSED");return 0;
}
'''


def main():
    reports = []
    with tempfile.TemporaryDirectory(prefix='winoid-zink-pipeline-') as folder:
        work = Path(folder)
        (work / 'shim.c').write_text(SHIM)
        (work / 'probe.c').write_text(PROBE)
        subprocess.run(['cc', '-shared', '-fPIC', '-Wall', '-Wextra', '-Werror',
                        '-I' + str(SOURCE / 'include'), str(work / 'shim.c'), '-ldl',
                        '-o', str(work / 'libvulkan.so.1')], check=True)
        subprocess.run(['cc', '-Wall', '-Wextra', '-Werror', '-I' + str(SOURCE / 'include'),
                        str(work / 'probe.c'), '-L' + str(LIB), '-lwinoid_zink',
                        '-Wl,-rpath,' + str(LIB), '-o', str(work / 'probe')], check=True)
        clean = {k: v for k, v in os.environ.items() if not k.startswith(
            ('LD_', 'MESA_', 'GALLIUM_', 'ZINK_', 'VK_', 'WINOID_'))}
        for mode in ['success', 'unknown-once', 'unknown-always', 'device-lost']:
            env = {**clean, 'LD_LIBRARY_PATH': str(work), 'GALLIUM_DRIVER': 'zink',
                   'LD_PRELOAD': str(ROOT / 'build/minecraft/host-cpu.so'),
                   'LIBGL_ALWAYS_SOFTWARE': 'true',
                   'MESA_LOG': 'file', 'MESA_GL_VERSION_OVERRIDE': '3.3', 'MESA_GLSL_VERSION_OVERRIDE': '330',
                   'MESA_SHADER_CACHE_DISABLE': 'true', 'LP_NUM_THREADS': '2',
                   'VK_DRIVER_FILES': '/usr/share/vulkan/icd.d/lvp_icd.json',
                   'VK_ICD_FILENAMES': '/usr/share/vulkan/icd.d/lvp_icd.json',
                   'NODEVICE_SELECT': '1', 'ZINK_DEBUG': 'noshobj,nobgc,nopc',
                   'WINOID_TEST_PIPELINE_MODE': mode}
            result = subprocess.run([str(work / 'probe')], env=env, capture_output=True, text=True, timeout=30)
            print(mode, result.returncode, result.stdout, result.stderr, flush=True)
            recovered = mode in ['success', 'unknown-once']
            assert result.returncode == (0 if recovered else -signal.SIGABRT), result
            assert ('PIPELINE_DRAW_PASSED' in result.stdout) == recovered, result
            retried = mode.startswith('unknown-')
            assert ('WINOID_GPU_PIPELINE_RETRY=' in result.stderr) == retried, result
            assert ('FIXTURE_RETRY_SAME_PIPELINE_STATE' in result.stderr) == retried, result
            assert result.stderr.count('FIXTURE_PIPELINE_CALL=') == (2 if retried else 1), result
            if recovered:
                assert 'WINOID_GPU_ERROR=' not in result.stderr, result
            else:
                assert 'WINOID_GPU_ERROR=zink_graphics_pipeline_unavailable' in result.stderr, result
                for marker in ['WINOID_GPU_PIPELINE_STATE=', 'WINOID_GPU_PIPELINE_DYNAMIC=',
                               'WINOID_GPU_PIPELINE_DEPTH=', 'WINOID_GPU_PIPELINE_BLEND=']:
                    assert marker in result.stderr, result
                expected = 'VK_ERROR_DEVICE_LOST' if mode == 'device-lost' else 'VK_ERROR_UNKNOWN'
                assert 'vkCreateGraphicsPipelines failed (' + expected + ')' in result.stderr, result
            reports.append(dict(mode=mode, exitCode=result.returncode, recovered=recovered,
                                retried=retried, passed=True))
    (ROOT / 'build/0729-pipeline-results.json').write_text(json.dumps(reports, indent=2) + '\n')
    print('ZINK_PIPELINE_FAILURE_TESTS_PASSED (real Zink, software Vulkan, injected failures)')


if __name__ == '__main__':
    main()
