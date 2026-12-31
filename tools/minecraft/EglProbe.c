/* Exercise the packaged Mesa/EGL runtime without Java or a desktop window. */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <link.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GL/glcorearb.h>

static int library_info(struct dl_phdr_info *info, size_t size, void *data) {
    (void)size;(void)data;
    const char *p=info->dlpi_name;
    if(strstr(p,"libEGL") || strstr(p,"libGL") || strstr(p,"libgallium") ||
       strstr(p,"libvulkan") || strstr(p,"libgbm") || strstr(p,"_dri.so"))
        printf("PROBE_DRIVER_LIBRARY=%s\n",p);
    return 0;
}

static int shader_triangle(PFNEGLGETPROCADDRESSPROC resolve, int gl33) {
#define GL_LOAD(type,name) type name=(type)resolve(#name)
    GL_LOAD(PFNGLCREATESHADERPROC,glCreateShader);
    GL_LOAD(PFNGLSHADERSOURCEPROC,glShaderSource);
    GL_LOAD(PFNGLCOMPILESHADERPROC,glCompileShader);
    GL_LOAD(PFNGLGETSHADERIVPROC,glGetShaderiv);
    GL_LOAD(PFNGLGETSHADERINFOLOGPROC,glGetShaderInfoLog);
    GL_LOAD(PFNGLCREATEPROGRAMPROC,glCreateProgram);
    GL_LOAD(PFNGLATTACHSHADERPROC,glAttachShader);
    GL_LOAD(PFNGLLINKPROGRAMPROC,glLinkProgram);
    GL_LOAD(PFNGLGETPROGRAMIVPROC,glGetProgramiv);
    GL_LOAD(PFNGLGETPROGRAMINFOLOGPROC,glGetProgramInfoLog);
    GL_LOAD(PFNGLUSEPROGRAMPROC,glUseProgram);
    GL_LOAD(PFNGLGENVERTEXARRAYSPROC,glGenVertexArrays);
    GL_LOAD(PFNGLBINDVERTEXARRAYPROC,glBindVertexArray);
    GL_LOAD(PFNGLVIEWPORTPROC,glViewport);
    GL_LOAD(PFNGLDRAWARRAYSPROC,glDrawArrays);
    GL_LOAD(PFNGLDELETEVERTEXARRAYSPROC,glDeleteVertexArrays);
    GL_LOAD(PFNGLDELETEPROGRAMPROC,glDeleteProgram);
    GL_LOAD(PFNGLDELETESHADERPROC,glDeleteShader);
    const char *version = gl33 ? "#version 330 core\n" : "#version 130\n";
    const char *body[] = {
        "void main(){vec2 p=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));gl_Position=vec4(p*2.0-1.0,0,1);}",
        "out vec4 color;void main(){color=vec4(0.25,0.5,0.75,1.0);}"
    };
    GLuint shaders[2]={0}, program=glCreateProgram(), vao=0;
    int result=0;
    for(int i=0;i<2;i++) {
        shaders[i]=glCreateShader(i ? GL_FRAGMENT_SHADER : GL_VERTEX_SHADER);
        const char *sources[]={version,body[i]};
        glShaderSource(shaders[i],2,sources,NULL);glCompileShader(shaders[i]);
        GLint ok=0;glGetShaderiv(shaders[i],GL_COMPILE_STATUS,&ok);
        if(!ok){char info[2048]={0};glGetShaderInfoLog(shaders[i],sizeof(info),NULL,info);fprintf(stderr,"PROBE_SHADER_ERROR=%s\n",info);goto done;}
        glAttachShader(program,shaders[i]);
    }
    glLinkProgram(program);
    GLint linked=0;glGetProgramiv(program,GL_LINK_STATUS,&linked);
    if(!linked){char info[2048]={0};glGetProgramInfoLog(program,sizeof(info),NULL,info);fprintf(stderr,"PROBE_LINK_ERROR=%s\n",info);goto done;}
    glGenVertexArrays(1,&vao);glBindVertexArray(vao);
    glViewport(0,0,1,1);glUseProgram(program);glDrawArrays(GL_TRIANGLES,0,3);
    result=1;
done:
    printf("PROBE_GLSL%d=%s\n",gl33?330:130,result?"passed":"failed");
    glUseProgram(0);
    if(vao)glDeleteVertexArrays(1,&vao);
    glDeleteProgram(program);
    for(int i=0;i<2;i++)if(shaders[i])glDeleteShader(shaders[i]);
    return result;
}

int main(void) {
    void *library=dlopen("libEGL.so.1",RTLD_NOW|RTLD_GLOBAL);
    if(!library) { fprintf(stderr,"%s\n",dlerror()); return 2; }
#define LOAD(type,name) type name=(type)dlsym(library,#name)
    LOAD(PFNEGLGETDISPLAYPROC,eglGetDisplay);
    LOAD(PFNEGLINITIALIZEPROC,eglInitialize);
    LOAD(PFNEGLBINDAPIPROC,eglBindAPI);
    LOAD(PFNEGLCHOOSECONFIGPROC,eglChooseConfig);
    LOAD(PFNEGLCREATECONTEXTPROC,eglCreateContext);
    LOAD(PFNEGLCREATEPBUFFERSURFACEPROC,eglCreatePbufferSurface);
    LOAD(PFNEGLMAKECURRENTPROC,eglMakeCurrent);
    LOAD(PFNEGLGETERRORPROC,eglGetError);
    LOAD(PFNEGLGETPROCADDRESSPROC,eglGetProcAddress);
    LOAD(PFNEGLDESTROYCONTEXTPROC,eglDestroyContext);
    LOAD(PFNEGLDESTROYSURFACEPROC,eglDestroySurface);
    LOAD(PFNEGLTERMINATEPROC,eglTerminate);
    EGLDisplay d=eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLConfig c; EGLint count=0;
    /* Match GLFW's RGBA8 window. An unspecified color format may select RGB565
     * on Android/VirGL and quantize a valid shader result to 57,125,189. */
    const EGLint config[]={EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_BIT,
        EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE};
    if(!eglInitialize(d,NULL,NULL)||!eglBindAPI(EGL_OPENGL_API)||
       !eglChooseConfig(d,config,&c,1,&count)||count!=1) {
        fprintf(stderr,"PROBE_EGL_INITIALIZE_ERROR=0x%x\n",eglGetError());
        dl_iterate_phdr(library_info,NULL);return 3;
    }
    const EGLint request[]={EGL_CONTEXT_MAJOR_VERSION_KHR,3,EGL_CONTEXT_MINOR_VERSION_KHR,3,
        EGL_CONTEXT_OPENGL_PROFILE_MASK_KHR,EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT_KHR,
        EGL_CONTEXT_FLAGS_KHR,EGL_CONTEXT_OPENGL_FORWARD_COMPATIBLE_BIT_KHR,EGL_NONE};
    EGLContext ctx=eglCreateContext(d,c,EGL_NO_CONTEXT,request);
    const int requested=ctx!=EGL_NO_CONTEXT;
    printf("PROBE_GL33_CONTEXT=%s EGL=0x%x\n",requested?"ok":"failed",eglGetError());
    if(!requested) {
        const EGLint lower[]={EGL_CONTEXT_MAJOR_VERSION_KHR,3,EGL_CONTEXT_MINOR_VERSION_KHR,0,EGL_NONE};
        ctx=eglCreateContext(d,c,EGL_NO_CONTEXT,lower);
        if(ctx==EGL_NO_CONTEXT) { printf("PROBE_GL30_ERROR=0x%x\n",eglGetError());return 4; }
    }
    const EGLint size[]={EGL_WIDTH,1,EGL_HEIGHT,1,EGL_NONE};
    EGLSurface s=eglCreatePbufferSurface(d,c,size);
    if(!eglMakeCurrent(d,s,s,ctx))return 5;
    PFNEGLGETCONFIGATTRIBPROC getConfig=(PFNEGLGETCONFIGATTRIBPROC)dlsym(library,"eglGetConfigAttrib");
    EGLint red=0,green=0,blue=0,alpha=0;
    getConfig(d,c,EGL_RED_SIZE,&red);getConfig(d,c,EGL_GREEN_SIZE,&green);
    getConfig(d,c,EGL_BLUE_SIZE,&blue);getConfig(d,c,EGL_ALPHA_SIZE,&alpha);
    printf("PROBE_COLOR_BITS=%d,%d,%d,%d\n",red,green,blue,alpha);
    PFNGLGETSTRINGPROC getString=(PFNGLGETSTRINGPROC)eglGetProcAddress("glGetString");
    PFNGLGETSTRINGIPROC getStringi=(PFNGLGETSTRINGIPROC)eglGetProcAddress("glGetStringi");
    PFNGLGETINTEGERVPROC getInteger=(PFNGLGETINTEGERVPROC)eglGetProcAddress("glGetIntegerv");
    printf("PROBE_GL_VERSION=%s\nPROBE_GL_RENDERER=%s\n",getString(GL_VERSION),getString(GL_RENDERER));
    printf("PROBE_GLSL_VERSION=%s\n",getString(GL_SHADING_LANGUAGE_VERSION));
    dl_iterate_phdr(library_info,NULL);
    const char *extensions[]={"GL_ARB_depth_clamp","GL_ARB_blend_func_extended","GL_ARB_timer_query",
        "GL_ARB_texture_buffer_object","GL_ARB_fragment_coord_conventions","GL_ARB_texture_compression_rgtc"};
    GLint n=0;getInteger(GL_NUM_EXTENSIONS,&n);
    for(unsigned i=0;i<sizeof(extensions)/sizeof(extensions[0]);i++) {
        int found=0;
        for(int j=0;j<n;j++)if(!strcmp((const char *)getStringi(GL_EXTENSIONS,j),extensions[i]))found=1;
        printf("PROBE_EXTENSION=%s:%d\n",extensions[i],found);
    }
    PFNGLCLEARCOLORPROC clearColor=(PFNGLCLEARCOLORPROC)eglGetProcAddress("glClearColor");
    PFNGLCLEARPROC clear=(PFNGLCLEARPROC)eglGetProcAddress("glClear");
    PFNGLREADPIXELSPROC readPixels=(PFNGLREADPIXELSPROC)eglGetProcAddress("glReadPixels");
    PFNGLGETERRORPROC getError=(PFNGLGETERRORPROC)eglGetProcAddress("glGetError");
    unsigned char pixel[4]={0};
    clearColor(0,0,0,1);clear(GL_COLOR_BUFFER_BIT);
    int shader_ok=shader_triangle(eglGetProcAddress,requested);
    readPixels(0,0,1,1,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
    GLenum error=getError();
    printf("PROBE_DRAW_PIXEL=%u,%u,%u,%u GL=0x%x\n",pixel[0],pixel[1],pixel[2],pixel[3],error);
    int draw_ok=shader_ok && error==GL_NO_ERROR && abs((int)pixel[0]-64)<=2 && abs((int)pixel[1]-128)<=2 && abs((int)pixel[2]-191)<=2 && pixel[3]==255;
    printf("PROBE_DRAW=%s\n",draw_ok?"passed":"failed");
    eglMakeCurrent(d,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
    eglDestroyContext(d,ctx);eglDestroySurface(d,s);eglTerminate(d);
    return draw_ok?(requested?0:10):11;
}
