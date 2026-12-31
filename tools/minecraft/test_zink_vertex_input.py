#!/usr/bin/env python3
"""Exercise real Zink's Wrapper compatibility selection and vertex layout keys.

Driver identity is a fixture; all shaders and draws run on lavapipe. This does
not reproduce the Qualcomm compiler or establish phone compatibility.
"""
import json
import os
from pathlib import Path
import signal
import subprocess
import tempfile
from test_zink_pipeline_failure import SHIM, ROOT, SOURCE, LIB

IDENTITY = r'''
static PFN_vkGetPhysicalDeviceProperties2 properties2;
static void VKAPI_CALL properties(VkPhysicalDevice device, VkPhysicalDeviceProperties2 *out) {
    properties2(device,out);
    for(VkBaseOutStructure *p=out->pNext;p;p=p->pNext) {
        if(p->sType==VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES &&
           getenv("WINOID_TEST_QUALCOMM"))
            ((VkPhysicalDeviceDriverProperties *)p)->driverID=VK_DRIVER_ID_QUALCOMM_PROPRIETARY;
        if(p->sType==VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_PROPERTIES &&
           getenv("WINOID_TEST_QUALCOMM"))
            ((VkPhysicalDeviceVulkan12Properties *)p)->driverID=VK_DRIVER_ID_QUALCOMM_PROPRIETARY;
    }
}
'''
HOOK = r'''
    if(!strcmp(name,"vkGetPhysicalDeviceProperties2") ||
       !strcmp(name,"vkGetPhysicalDeviceProperties2KHR")) {
        properties2=(PFN_vkGetPhysicalDeviceProperties2)result;
        return (PFN_vkVoidFunction)properties;
    }
'''
CHECK = r'''
    int dynamic=0;
    for(uint32_t s=0;s<info->pDynamicState->dynamicStateCount;s++)
        dynamic |= info->pDynamicState->pDynamicStates[s]==VK_DYNAMIC_STATE_VERTEX_INPUT_EXT;
    if(getenv("WINOID_TEST_EXPECT_STATIC")) {
        if(dynamic || !info->pVertexInputState)exit(80);
        fprintf(stderr,"FIXTURE_STATIC_VERTEX_INPUT attributes=%u\n",
                info->pVertexInputState->vertexAttributeDescriptionCount);
    } else {
        if(!dynamic)exit(81);
        fprintf(stderr,"FIXTURE_DYNAMIC_VERTEX_INPUT\n");
    }
'''

PROBE = r'''
#define GL_GLEXT_PROTOTYPES
#include <GL/osmesa.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <stddef.h>
#include <sys/resource.h>
static GLuint shader(GLenum type,const char *source) {
    GLuint s=glCreateShader(type);GLint ok;
    glShaderSource(s,1,&source,NULL);glCompileShader(s);
    glGetShaderiv(s,GL_COMPILE_STATUS,&ok);
    if(!ok){char log[4096];glGetShaderInfoLog(s,sizeof(log),NULL,log);fputs(log,stderr);exit(10);}
    return s;
}
int main(void) {
    const struct rlimit limit={0,0};setrlimit(RLIMIT_CORE,&limit);
    const int attributes[]={OSMESA_FORMAT,OSMESA_RGBA,OSMESA_DEPTH_BITS,24,
        OSMESA_PROFILE,OSMESA_CORE_PROFILE,OSMESA_CONTEXT_MAJOR_VERSION,3,OSMESA_CONTEXT_MINOR_VERSION,3,0};
    OSMesaContext context=OSMesaCreateContextAttribs(attributes,NULL);
    unsigned char pixels[32*32*4];
    if(!context || !OSMesaMakeCurrent(context,pixels,GL_UNSIGNED_BYTE,32,32))return 1;
    GLuint program=glCreateProgram();
    glAttachShader(program,shader(GL_VERTEX_SHADER,
        "#version 330 core\nlayout(location=0) in vec2 pos;layout(location=1) in uvec4 color;"
        "flat out vec4 c;void main(){gl_Position=vec4(pos,0,1);c=vec4(color)/255.0;}"));
    glAttachShader(program,shader(GL_FRAGMENT_SHADER,
        "#version 330 core\nflat in vec4 c;out vec4 result;void main(){result=c;}"));
    glLinkProgram(program);GLint ok;glGetProgramiv(program,GL_LINK_STATUS,&ok);if(!ok)return 2;
    glUseProgram(program);
    struct floats {float x,y,pad;} fp[]={{-1,-1,0},{1,-1,0},{-1,1,0},{1,1,0}};
    struct shorts {int16_t x,y,pad[2];} sp[]={{-32767,-32767,{0}},{32767,-32767,{0}},
        {-32767,32767,{0}},{32767,32767,{0}}};
    const uint16_t indices[]={0,1,2,2,1,3};
    GLuint vao[2],vbo[2],ebo,color;
    glGenVertexArrays(2,vao);glGenBuffers(2,vbo);glGenBuffers(1,&ebo);glGenBuffers(1,&color);
    for(int i=0;i<2;i++){
        glBindVertexArray(vao[i]);glBindBuffer(GL_ARRAY_BUFFER,vbo[i]);
        glBufferData(GL_ARRAY_BUFFER,i?sizeof(sp):sizeof(fp),i?(void*)sp:(void*)fp,GL_STATIC_DRAW);
        glVertexAttribPointer(0,2,i?GL_SHORT:GL_FLOAT,i?GL_TRUE:GL_FALSE,
            i?sizeof(struct shorts):sizeof(struct floats),NULL);glEnableVertexAttribArray(0);
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,ebo);
        glBufferData(GL_ELEMENT_ARRAY_BUFFER,sizeof(indices),indices,GL_STATIC_DRAW);
        glBindBuffer(GL_ARRAY_BUFFER,color);
        glVertexAttribIPointer(1,4,GL_UNSIGNED_BYTE,4,NULL);glEnableVertexAttribArray(1);
        glVertexAttribDivisor(1,1);
    }
    glEnable(GL_DEPTH_TEST);glEnable(GL_BLEND);glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);
    setenv("WINOID_TEST_ARMED","1",1);
    for(int frame=0;frame<6;frame++){
        unsigned char expected[]={frame%2?255:0,frame%2?0:255,0,255};
        glBindVertexArray(vao[frame%2]);glBindBuffer(GL_ARRAY_BUFFER,color);
        glBufferData(GL_ARRAY_BUFFER,4,expected,GL_STREAM_DRAW);
        glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT);
        glDrawElementsInstanced(GL_TRIANGLES,6,GL_UNSIGNED_SHORT,NULL,1);glFinish();
        unsigned char pixel[4];glReadPixels(16,16,1,1,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
        if(glGetError())return 3;
        for(int c=0;c<4;c++)if(pixel[c]!=expected[c])return 4;
        printf("VERTEX_FRAME_%d=%u,%u,%u,%u\n",frame,pixel[0],pixel[1],pixel[2],pixel[3]);
    }
    OSMesaDestroyContext(context);puts("VERTEX_LAYOUT_DRAW_PASSED");return 0;
}
'''


def main():
    shim = SHIM.replace('static unsigned calls;', IDENTITY + '\nstatic unsigned calls;')
    success = 'if(!strcmp(mode,"success"))return create(device,cache,count,info,alloc,out);'
    assert success in shim
    shim = shim.replace(success, CHECK + '\n    ' + success)
    shim = shim.replace('PFN_vkVoidFunction result=gipa(instance,name);',
                        'PFN_vkVoidFunction result=gipa(instance,name);' + HOOK)
    shim = shim.replace('if(!strcmp(all[i].extensionName,"VK_EXT_graphics_pipeline_library") ||',
                        'if(getenv("WINOID_TEST_EDS2") && '
                        '!strcmp(all[i].extensionName,"VK_EXT_extended_dynamic_state3"))continue;\n'
                        '        if(!strcmp(all[i].extensionName,"VK_EXT_graphics_pipeline_library") ||')
    reports = []
    with tempfile.TemporaryDirectory(prefix='winoid-zink-vertex-') as folder:
        work = Path(folder)
        (work / 'shim.c').write_text(shim)
        (work / 'probe.c').write_text(PROBE)
        subprocess.run(['cc', '-shared', '-fPIC', '-Wall', '-Wextra', '-Werror',
                        '-I' + str(SOURCE / 'include'), str(work / 'shim.c'), '-ldl',
                        '-o', str(work / 'libvulkan.so.1')], check=True)
        subprocess.run(['cc', '-Wall', '-Wextra', '-Werror', '-I' + str(SOURCE / 'include'),
                        str(work / 'probe.c'), '-L' + str(LIB), '-lwinoid_zink',
                        '-Wl,-rpath,' + str(LIB), '-o', str(work / 'probe')], check=True)
        clean = {k: v for k, v in os.environ.items() if not k.startswith(
            ('LD_', 'MESA_', 'GALLIUM_', 'ZINK_', 'VK_', 'WINOID_'))}
        for name, extra, static in [
            ('normal', {}, False),
            ('wrapper-other-driver', {'WINOID_CUSTOM_DRIVER_LOADER': 'wrapper'}, False),
            ('qualcomm-system', {'WINOID_TEST_QUALCOMM': '1'}, False),
            ('qualcomm-adrenotools', {'WINOID_TEST_QUALCOMM': '1', 'WINOID_CUSTOM_DRIVER_LOADER': 'adrenotools'}, False),
            ('qualcomm-wrapper', {'WINOID_TEST_QUALCOMM': '1', 'WINOID_CUSTOM_DRIVER_LOADER': 'wrapper',
                                  'WINOID_TEST_EXPECT_STATIC': '1'}, True),
            ('qualcomm-wrapper-eds2', {'WINOID_TEST_QUALCOMM': '1', 'WINOID_CUSTOM_DRIVER_LOADER': 'wrapper',
                                       'WINOID_TEST_EXPECT_STATIC': '1', 'WINOID_TEST_EDS2': '1'}, True),
            ('qualcomm-wrapper-persistent-failure', {'WINOID_TEST_QUALCOMM': '1',
                'WINOID_CUSTOM_DRIVER_LOADER': 'wrapper', 'WINOID_TEST_EXPECT_STATIC': '1',
                'WINOID_TEST_EDS2': '1', 'WINOID_TEST_PIPELINE_MODE': 'unknown-always'}, True),
        ]:
            env = {**clean, 'LD_LIBRARY_PATH': str(work), 'GALLIUM_DRIVER': 'zink',
                   'LD_PRELOAD': str(ROOT / 'build/minecraft/host-cpu.so'),
                   'LIBGL_ALWAYS_SOFTWARE': 'true', 'MESA_LOG': 'file',
                   'MESA_GL_VERSION_OVERRIDE': '3.3', 'MESA_GLSL_VERSION_OVERRIDE': '330',
                   'MESA_SHADER_CACHE_DISABLE': 'true', 'LP_NUM_THREADS': '2',
                   'VK_DRIVER_FILES': '/usr/share/vulkan/icd.d/lvp_icd.json',
                   'VK_ICD_FILENAMES': '/usr/share/vulkan/icd.d/lvp_icd.json',
                   'NODEVICE_SELECT': '1', 'ZINK_DEBUG': 'noshobj,nobgc,nopc',
                   'WINOID_TEST_PIPELINE_MODE': 'success', **extra}
            result = subprocess.run([str(work / 'probe')], env=env, capture_output=True, text=True, timeout=40)
            print(name, result.returncode, result.stdout, result.stderr, flush=True)
            failed = extra.get('WINOID_TEST_PIPELINE_MODE') == 'unknown-always'
            if failed:
                assert result.returncode == -signal.SIGABRT, result
                assert 'WINOID_GPU_ERROR=zink_graphics_pipeline_unavailable' in result.stderr, result
                assert result.stderr.count('WINOID_GPU_PIPELINE_ATTRIBUTE=') == 2, result
                assert 'vertex_input:static' in result.stderr, result
                assert 'WINOID_GPU_PIPELINE_RETRY_RESULT=VK_ERROR_UNKNOWN' in result.stderr, result
                assert 'VERTEX_LAYOUT_DRAW_PASSED' not in result.stdout, result
            else:
                assert result.returncode == 0 and 'VERTEX_LAYOUT_DRAW_PASSED' in result.stdout, result
            assert ('WINOID_GPU_ZINK_VERTEX_INPUT=static' in result.stderr) == static, result
            assert ('FIXTURE_STATIC_VERTEX_INPUT' in result.stderr) == static, result
            if static:
                assert result.stderr.count('FIXTURE_STATIC_VERTEX_INPUT') >= 2, result
                assert 'attributes=2' in result.stderr, result
            reports.append(dict(mode=name, staticVertexInput=static, frames=0 if failed else 6,
                                injectedFailure=failed, passed=True))
    (ROOT / 'build/0730-vertex-results.json').write_text(json.dumps(reports, indent=2) + '\n')
    print('ZINK_VERTEX_INPUT_TESTS_PASSED (software GPU; fixture identity)')


if __name__ == '__main__':
    main()
