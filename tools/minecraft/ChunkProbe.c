#define GL_GLEXT_PROTOTYPES
#include <GL/glcorearb.h>
#include <EGL/egl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include "chunk_shaders.h"

static void attach(GLuint program, GLenum stage, const char *source) {
    GLuint shader = glCreateShader(stage);
    glShaderSource(shader, 1, &source, NULL);
    glCompileShader(shader);
    GLint compiled;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
    if (!compiled) {
        char log[4096];
        glGetShaderInfoLog(shader, sizeof(log), NULL, log);
        fputs(log, stderr);
        exit(2);
    }
    glAttachShader(program, shader);
    glDeleteShader(shader);
}

static void draw(int cutout) {
    GLuint program = glCreateProgram();
    attach(program, GL_VERTEX_SHADER, vertex_source);
    attach(program, GL_FRAGMENT_SHADER, cutout ? cutout_source : opaque_source);
    glBindAttribLocation(program, 0, "a_Position");
    glBindAttribLocation(program, 1, "a_Color");
    glBindAttribLocation(program, 2, "a_TexCoord");
    glBindAttribLocation(program, 3, "a_LightAndData");
    glLinkProgram(program);
    GLint linked;
    glGetProgramiv(program, GL_LINK_STATUS, &linked);
    if (!linked) {
        char log[4096];
        glGetProgramInfoLog(program, sizeof(log), NULL, log);
        fputs(log, stderr);
        exit(3);
    }
    glUseProgram(program);
    const float identity[] = {1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};
    glUniformMatrix4fv(glGetUniformLocation(program, "u_ProjectionMatrix"), 1, GL_FALSE, identity);
    glUniformMatrix4fv(glGetUniformLocation(program, "u_ModelViewMatrix"), 1, GL_FALSE, identity);
    glUniform2f(glGetUniformLocation(program, "u_EnvironmentFog"), 10, 20);
    glUniform2f(glGetUniformLocation(program, "u_RenderFog"), 10, 20);
    glUniform2f(glGetUniformLocation(program, "u_TexelSize"), .25f, .25f);
    glUniform4f(glGetUniformLocation(program, "u_FogColor"), 0, 0, 1, 1);
    glUniform1i(glGetUniformLocation(program, "u_CurrentTime"), 20);
    glUniform1f(glGetUniformLocation(program, "u_FadePeriodInv"), .1f);
    glUniformBlockBinding(program, glGetUniformBlockIndex(program, "ChunkData"), 0);
    GLuint vao, buffers[2], textures[2];
    glGenVertexArrays(1, &vao);
    glBindVertexArray(vao);
    glGenBuffers(2, buffers);
    glBindBuffer(GL_UNIFORM_BUFFER, buffers[0]);
    int fades[256] = {0};
    fades[255] = 15;
    glBufferData(GL_UNIFORM_BUFFER, sizeof(fades), fades, GL_STATIC_DRAW);
    glBindBufferBase(GL_UNIFORM_BUFFER, 0, buffers[0]);
    /* The probe pixel maps to atlas texel (1,1). Use a different light-map
     * texel (0,1) to detect xy swaps and reads from the wrong attribute. */
    glGenTextures(2, textures);
    glBindTexture(GL_TEXTURE_2D, textures[0]);
    const uint8_t atlas[16][4] = {[5] = {255,255,255,255}};
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE, atlas);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glUniform1i(glGetUniformLocation(program, "u_LightTex"), 1);
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, textures[1]);
    const uint8_t light[4][4] = {[2] = {255,255,255,255}};
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, light);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glActiveTexture(GL_TEXTURE0);
    glBindBuffer(GL_ARRAY_BUFFER, buffers[1]);
    glVertexAttribIPointer(0, 2, GL_UNSIGNED_INT, 20, NULL);
    glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, GL_TRUE, 20, (void *)8);
    glVertexAttribIPointer(3, 4, GL_UNSIGNED_BYTE, 20, (void *)16);
    for (unsigned index = 0; index < 4; index++) glEnableVertexAttribArray(index);
    glEnable(GL_DEPTH_TEST);
    glDepthFunc(GL_LEQUAL);
    glEnable(GL_CULL_FACE);
    for (int frame = 0; frame < 8; frame++) {
        int last = frame & 1;
        int fog = frame >= 6;
        int alpha = frame == 4 || frame == 5 ? 64 : 255;
        int discarded = cutout && frame == 4;
        glUniform2f(glGetUniformLocation(program, "u_RenderFog"), fog ? 0 : 10, fog ? 1 : 20);
        glVertexAttribIPointer(2, 2, frame == 1 ? GL_SHORT : GL_UNSIGNED_SHORT, 20, (void *)12);
        glUniform3f(glGetUniformLocation(program, "u_RegionOffset"), -112*last, -48*last, -112*last);
        glUniform1i(glGetUniformLocation(program, "u_UseRGSS"), (frame >> 1) & 1);
        struct vertex { uint32_t position[2]; uint8_t color[4]; uint16_t uv[2]; uint8_t meta[4]; } vertices[3];
        _Static_assert(sizeof(struct vertex) == 20, "chunk stride");
        for (int index = 0; index < 3; index++) {
            uint32_t horizontal = index == 1 ? 352 : 224;
            uint32_t vertical = index == 2 ? 352 : 224;
            vertices[index] = (struct vertex){{horizontal | (vertical << 10) | (256 << 20), 0},
                {255,0,0,alpha}, {index == 1 ? 32767 : 0, index == 2 ? 32767 : 0},
                {64,192,frame == 5 ? 0 : 4,255*last}};
        }
        glBufferData(GL_ARRAY_BUFFER, sizeof(vertices), vertices, GL_STREAM_DRAW);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        uint8_t pixel[4];
        glReadPixels(4, 4, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
        GLenum error = glGetError();
        printf("CHUNK cutout=%d frame=%d rgba=%u,%u,%u,%u GL=0x%x\n", cutout, frame,
               pixel[0], pixel[1], pixel[2], pixel[3], error);
        int red = discarded || fog ? 0 : last ? 128 : 255;
        int blue = fog ? 255 : last ? 128 : 0;
        if (error || abs(pixel[0] - red) > 1 || pixel[1] || abs(pixel[2] - blue) > 1 ||
            pixel[3] != (discarded ? 0 : alpha)) exit(4);
    }
    glDeleteTextures(2, textures);
    glDeleteBuffers(2, buffers);
    glDeleteVertexArrays(1, &vao);
    glDeleteProgram(program);
}

int main(void) {
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    EGLConfig config;
    EGLint count;
    const EGLint options[] = {EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_BIT,
        EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_DEPTH_SIZE,24,EGL_NONE};
    if (!eglInitialize(display, NULL, NULL) || !eglBindAPI(EGL_OPENGL_API) ||
        !eglChooseConfig(display, options, &config, 1, &count) || count != 1) return 1;
    const EGLint version[] = {EGL_CONTEXT_MAJOR_VERSION,3,EGL_CONTEXT_MINOR_VERSION,3,
        EGL_CONTEXT_OPENGL_PROFILE_MASK,EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT,EGL_NONE};
    const EGLint size[] = {EGL_WIDTH,8,EGL_HEIGHT,8,EGL_NONE};
    EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, version);
    EGLSurface surface = eglCreatePbufferSurface(display, config, size);
    if (!eglMakeCurrent(display, surface, surface, context)) return 1;
    printf("CHUNK_RENDERER=%s\n", glGetString(GL_RENDERER));
    draw(0);
    draw(1);
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroyContext(display, context);
    eglDestroySurface(display, surface);
    eglTerminate(display);
    return 0;
}
