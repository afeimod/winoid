#!/usr/bin/env python3
"""Real Zink draws using the failed world's four attribute formats.

Identity is simulated; shader compilation and readback use lavapipe. Checks
static strides and render-state cache transitions, not the Adreno compiler.
"""
import json
import os
from pathlib import Path
import signal
import subprocess
import tempfile
from test_zink_pipeline_failure import SHIM, ROOT, SOURCE, LIB
from test_zink_vertex_input import IDENTITY, HOOK

CHECK = r'''
    int dynamic_vertex=0, extended=0;
    for(uint32_t s=0;s<info->pDynamicState->dynamicStateCount;s++) {
        VkDynamicState d=info->pDynamicState->pDynamicStates[s];
        dynamic_vertex |= d==VK_DYNAMIC_STATE_VERTEX_INPUT_EXT;
        switch(d) {
        case VK_DYNAMIC_STATE_VIEWPORT:case VK_DYNAMIC_STATE_SCISSOR:
        case VK_DYNAMIC_STATE_LINE_WIDTH:case VK_DYNAMIC_STATE_DEPTH_BIAS:
        case VK_DYNAMIC_STATE_BLEND_CONSTANTS:case VK_DYNAMIC_STATE_STENCIL_REFERENCE:break;
        default:extended=1;fprintf(stderr,"FIXTURE_UNEXPECTED_DYNAMIC=%u\n",d);
        }
    }
    if(getenv("WINOID_TEST_EXPECT_STATIC")) {
        if(dynamic_vertex || extended || !info->pVertexInputState)exit(80);
        const VkPipelineVertexInputStateCreateInfo *vi=info->pVertexInputState;
        if(vi->vertexAttributeDescriptionCount!=4 || vi->vertexBindingDescriptionCount!=4)exit(81);
        const VkFormat formats[]={VK_FORMAT_R32G32_UINT,VK_FORMAT_R8G8B8A8_UNORM,
            VK_FORMAT_R16G16_UINT,VK_FORMAT_R8G8B8A8_UINT};
        for(uint32_t i=0;i<4;i++) {
            const VkVertexInputAttributeDescription *a=&vi->pVertexAttributeDescriptions[i];
            if(a->location>=4 || a->format!=formats[a->location])exit(82);
            uint32_t stride=vi->pVertexBindingDescriptions[i].stride;
            if(stride!=20 && stride!=24)exit(83);
        }
        fprintf(stderr,"FIXTURE_STATIC_PIPELINE stride=%u dynamic=%u\n",
            vi->pVertexBindingDescriptions[0].stride,info->pDynamicState->dynamicStateCount);
    } else if(!dynamic_vertex || !extended)exit(84);
'''

PROBE = r'''
#define GL_GLEXT_PROTOTYPES
#include <GL/osmesa.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <stddef.h>
#include <string.h>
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
    const int attrs[]={OSMESA_FORMAT,OSMESA_RGBA,OSMESA_DEPTH_BITS,24,OSMESA_STENCIL_BITS,8,
        OSMESA_PROFILE,OSMESA_CORE_PROFILE,OSMESA_CONTEXT_MAJOR_VERSION,3,OSMESA_CONTEXT_MINOR_VERSION,3,0};
    OSMesaContext context=OSMesaCreateContextAttribs(attrs,NULL);
    unsigned char pixels[32*32*4];
    if(!context || !OSMesaMakeCurrent(context,pixels,GL_UNSIGNED_BYTE,32,32))return 1;
    GLuint program=glCreateProgram();
    glAttachShader(program,shader(GL_VERTEX_SHADER,
        "#version 330 core\nlayout(location=0) in uvec2 pos;layout(location=1) in vec4 color;"
        "layout(location=2) in uvec2 uv;layout(location=3) in uvec4 meta;"
        "flat out vec4 c;void main(){gl_Position=vec4(vec2(pos)/1024.0-1.0,0,1);"
        "c=color*float(all(equal(uv,meta.xy)) && meta.z==17u && meta.w==255u);}"));
    glAttachShader(program,shader(GL_FRAGMENT_SHADER,
        "#version 330 core\nflat in vec4 c;uniform int overlay;out vec4 result;"
        "void main(){result=overlay==1?vec4(0,0,1,1):c;}"));
    glLinkProgram(program);GLint ok;glGetProgramiv(program,GL_LINK_STATUS,&ok);if(!ok)return 2;
    glUseProgram(program);GLint overlay=glGetUniformLocation(program,"overlay");
    GLuint vao,vbo,ebo;glGenVertexArrays(1,&vao);glGenBuffers(1,&vbo);glGenBuffers(1,&ebo);
    glBindVertexArray(vao);glBindBuffer(GL_ELEMENT_ARRAY_BUFFER,ebo);
    const uint16_t indices[]={0,1,2,2,1,3,0,1,2,3};
    glBufferData(GL_ELEMENT_ARRAY_BUFFER,sizeof(indices),indices,GL_STATIC_DRAW);
    struct vertex {uint32_t pos[2];uint8_t color[4];uint16_t uv[2];uint8_t meta[4];};
    _Static_assert(sizeof(struct vertex)==20,"packed vertex size");
    setenv("WINOID_TEST_ARMED","1",1);
    /* Both strides, then return to old stride/state combinations. */
    for(int frame=0;frame<84;frame++) {
        int kind=frame%14,stride=((frame/14)%2)?24:20;
        unsigned char data[4*24]={0};
        for(int i=0;i<4;i++) {
            struct vertex v={{(i%2)*2048,(i/2)*2048},{255,0,0,255},{19,31},{19,31,17,255}};
            if(frame>=28){v.color[0]=0;v.color[1]=255;}
            memcpy(data+i*stride,&v,sizeof(v));
        }
        glBindBuffer(GL_ARRAY_BUFFER,vbo);glBufferData(GL_ARRAY_BUFFER,4*stride,data,GL_STREAM_DRAW);
        glVertexAttribIPointer(0,2,GL_UNSIGNED_INT,stride,(void*)offsetof(struct vertex,pos));
        glVertexAttribPointer(1,4,GL_UNSIGNED_BYTE,GL_TRUE,stride,(void*)offsetof(struct vertex,color));
        glVertexAttribIPointer(2,2,GL_UNSIGNED_SHORT,stride,(void*)offsetof(struct vertex,uv));
        glVertexAttribIPointer(3,4,GL_UNSIGNED_BYTE,stride,(void*)offsetof(struct vertex,meta));
        for(int i=0;i<4;i++)glEnableVertexAttribArray(i);
        glColorMask(1,1,1,1);glDepthMask(1);glStencilMask(255);glClearDepth(1);glClearStencil(3);
        glDisable(GL_SCISSOR_TEST);glClearColor(0,0,0,1);
        glClear(GL_COLOR_BUFFER_BIT|GL_DEPTH_BUFFER_BIT|GL_STENCIL_BUFFER_BIT);
        glEnable(GL_DEPTH_TEST);glDepthFunc(GL_LESS);
        glDisable(GL_CULL_FACE);glCullFace(GL_FRONT);glFrontFace(GL_CCW);
        glDisable(GL_BLEND);glDisable(GL_STENCIL_TEST);glDisable(GL_RASTERIZER_DISCARD);
        glUniform1i(overlay,0);
        unsigned char expected[]={frame>=28?0:255,frame>=28?255:0,0,255};
        switch(kind) {
        case 1:glDepthFunc(GL_GREATER);memset(expected,0,3);break;
        case 2:glDepthFunc(GL_GREATER);glDisable(GL_DEPTH_TEST);break;
        case 3:glDepthMask(0);expected[0]=expected[1]=0;expected[2]=255;break;
        case 4:glColorMask(0,0,1,1);memset(expected,0,3);break;
        case 5:glEnable(GL_CULL_FACE);memset(expected,0,3);break;
        case 6:glEnable(GL_CULL_FACE);glFrontFace(GL_CW);break;
        case 7:glEnable(GL_BLEND);glBlendFunc(GL_ZERO,GL_ONE);memset(expected,0,3);break;
        case 8:glEnable(GL_BLEND);glBlendColor(.25,.25,.25,1);glBlendFunc(GL_CONSTANT_COLOR,GL_ZERO);
            expected[0]=expected[0]?64:0;expected[1]=expected[1]?64:0;break;
        case 10:glEnable(GL_RASTERIZER_DISCARD);memset(expected,0,3);break;
        case 11:glEnable(GL_STENCIL_TEST);glStencilFunc(GL_EQUAL,4,255);memset(expected,0,3);break;
        case 12:glEnable(GL_STENCIL_TEST);glStencilFunc(GL_EQUAL,3,255);break;
        case 13:glEnable(GL_SCISSOR_TEST);glScissor(0,0,8,8);memset(expected,0,3);break;
        }
        glDrawElements(kind==9?GL_TRIANGLE_STRIP:GL_TRIANGLES,kind==9?4:6,
            GL_UNSIGNED_SHORT,(void*)(uintptr_t)(kind==9?12:0));
        if(kind==3){glUniform1i(overlay,1);glDrawElements(GL_TRIANGLES,6,GL_UNSIGNED_SHORT,NULL);}
        glFinish();unsigned char pixel[4];glReadPixels(16,16,1,1,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
        GLenum error=glGetError();
        for(int c=0;c<4;c++)if(error || abs((int)pixel[c]-expected[c])>1) {
            fprintf(stderr,"FRAME_FAILED=%d kind=%d channel=%d got=%u expected=%u GL=0x%x\n",
                frame,kind,c,pixel[c],expected[c],error);return 3;
        }
        printf("STATIC_FRAME_%d=%u,%u,%u,%u stride=%d kind=%d\n",
            frame,pixel[0],pixel[1],pixel[2],pixel[3],stride,kind);
    }
    OSMesaDestroyContext(context);puts("STATIC_PIPELINE_DRAW_PASSED");return 0;
}
'''


def main():
    shim = SHIM.replace('static unsigned calls;', IDENTITY + '\nstatic unsigned calls;')
    shim = shim.replace('PFN_vkVoidFunction result=gipa(instance,name);',
                        'PFN_vkVoidFunction result=gipa(instance,name);' + HOOK)
    shim = shim.replace('    calls++;', CHECK + '\n    calls++;')
    shim = shim.replace('    } else exit(95);',
                        '    } else if(!strcmp(mode,"unknown-once"))return create(device,cache,count,info,alloc,out); else exit(95);')
    reports = []
    with tempfile.TemporaryDirectory(prefix='winoid-zink-static-') as folder:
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
        identities = [
            ('normal', {}, False),
            ('wrapper-other-driver', {'WINOID_CUSTOM_DRIVER_LOADER': 'wrapper'}, False),
            ('qualcomm-system', {'WINOID_TEST_QUALCOMM': '1'}, False),
            ('qualcomm-adrenotools', {'WINOID_TEST_QUALCOMM': '1', 'WINOID_CUSTOM_DRIVER_LOADER': 'adrenotools'}, False),
            ('qualcomm-wrapper', {'WINOID_TEST_QUALCOMM': '1', 'WINOID_CUSTOM_DRIVER_LOADER': 'wrapper',
                                  'WINOID_TEST_EXPECT_STATIC': '1'}, True),
        ]
        cases = [(name, extra, static, 'success') for name, extra, static in identities]
        cases += [(identities[-1][0] + '-' + mode, identities[-1][1], True, mode)
                  for mode in ['unknown-once', 'unknown-always', 'device-lost']]
        for name, extra, static, mode in cases:
            env = {**clean, 'LD_LIBRARY_PATH': str(work), 'GALLIUM_DRIVER': 'zink',
                   'LD_PRELOAD': str(ROOT / 'build/minecraft/host-cpu.so'),
                   'LIBGL_ALWAYS_SOFTWARE': 'true', 'MESA_LOG': 'file',
                   'MESA_GL_VERSION_OVERRIDE': '3.3', 'MESA_GLSL_VERSION_OVERRIDE': '330',
                   'MESA_SHADER_CACHE_DISABLE': 'true', 'LP_NUM_THREADS': '2',
                   'VK_DRIVER_FILES': '/usr/share/vulkan/icd.d/lvp_icd.json',
                   'VK_ICD_FILENAMES': '/usr/share/vulkan/icd.d/lvp_icd.json',
                   'NODEVICE_SELECT': '1', 'ZINK_DEBUG': 'noshobj,nobgc,nopc',
                   'WINOID_TEST_PIPELINE_MODE': mode, **extra}
            result = subprocess.run([str(work / 'probe')], env=env, capture_output=True, text=True, timeout=45)
            print(name, result.returncode, result.stdout, result.stderr, flush=True)
            failed = mode in ['unknown-always', 'device-lost']
            assert result.returncode == (-signal.SIGABRT if failed else 0), result
            assert ('WINOID_GPU_ZINK_PIPELINE=static' in result.stderr) == static, result
            assert ('WINOID_GPU_ZINK_SHADER_INPUTS=vector' in result.stderr) == static, result
            assert result.stderr.count('WINOID_GPU_PIPELINE_SPIRV=') == (2 if failed else 0), result
            assert ('STATIC_PIPELINE_DRAW_PASSED' in result.stdout) != failed, result
            assert ('WINOID_GPU_PIPELINE_RETRY=' in result.stderr) == mode.startswith('unknown-'), result
            if failed:
                assert 'WINOID_GPU_PIPELINE_SPIRV=stage:vertex ' in result.stderr, result
                assert 'WINOID_GPU_PIPELINE_SPIRV=stage:fragment ' in result.stderr, result
                assert 'inputs:4 component_decorations:0' in result.stderr, result
                assert 'WINOID_GPU_ERROR=zink_graphics_pipeline_unavailable' in result.stderr, result
                assert 'stride_dynamic:0' in result.stderr, result
                assert result.stderr.count('WINOID_GPU_PIPELINE_BINDING=') == 4, result
                assert result.stderr.count('WINOID_GPU_PIPELINE_DYNAMIC=') == 6, result
            elif static:
                for stride in [20, 24]:
                    assert 'FIXTURE_STATIC_PIPELINE stride=' + str(stride) in result.stderr, result
            reports.append(dict(mode=name, staticPipeline=static, frames=0 if failed else 84,
                                pipelineMode=mode, passed=True))
    (ROOT / 'build/0731-static-results.json').write_text(json.dumps(reports, indent=2) + '\n')
    print('ZINK_STATIC_PIPELINE_TESTS_PASSED (software Vulkan; simulated identity)')


if __name__ == '__main__':
    main()
