#define GL_GLEXT_PROTOTYPES
#include <GLFW/glfw3.h>
#include <GL/glext.h>
#include <unistd.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <time.h>
int main(void) {
    int commands[2]; if(pipe(commands)||dup2(commands[0],0)<0)return 2;
    if(!glfwInit())return 3;
    glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,3); glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
    glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
    GLFWwindow* w=glfwCreateWindow(640,360,"display test",NULL,NULL); if(!w)return 4;
    glfwMakeContextCurrent(w);
    typedef const unsigned char* (*GetString)(unsigned int);
    GetString string=(GetString)glfwGetProcAddress("glGetString");
    fprintf(stderr,"DISPLAY_TEST_RENDERER=%s\n",string(GL_RENDERER));
#define LOAD(name) __typeof__(&name) p##name=(__typeof__(&name))glfwGetProcAddress(#name)
    LOAD(glGenBuffers); LOAD(glBindBuffer); LOAD(glBufferData); LOAD(glPixelStorei);
    LOAD(glDisable); LOAD(glClearColor); LOAD(glClear); LOAD(glEnable); LOAD(glScissor);
    LOAD(glGetIntegerv); LOAD(glGetError); LOAD(glDeleteBuffers);
#define glGenBuffers pglGenBuffers
#define glBindBuffer pglBindBuffer
#define glBufferData pglBufferData
#define glPixelStorei pglPixelStorei
#define glDisable pglDisable
#define glClearColor pglClearColor
#define glClear pglClear
#define glEnable pglEnable
#define glScissor pglScissor
#define glGetIntegerv pglGetIntegerv
#define glGetError pglGetError
#define glDeleteBuffers pglDeleteBuffers
    GLuint pack; glGenBuffers(1,&pack); glBindBuffer(GL_PIXEL_PACK_BUFFER,pack);
    glBufferData(GL_PIXEL_PACK_BUFFER,64,NULL,GL_STREAM_READ);
    glPixelStorei(GL_PACK_ROW_LENGTH,17); glPixelStorei(GL_PACK_SKIP_ROWS,2);
    glPixelStorei(GL_PACK_SKIP_PIXELS,3); glPixelStorei(GL_PACK_ALIGNMENT,8);
    const char *duration=getenv("WINOID_PROBE_SECONDS");
    double seconds=duration?strtod(duration,NULL):0, started=glfwGetTime();
    int frames=0;
    for(int i=0;seconds>0?(i<8||glfwGetTime()-started<seconds):i<80;i++) {
        if(!duration && i==8) { int32_t resize[]={12,800,450}; if(write(commands[1],resize,sizeof(resize))!=sizeof(resize))return 5; }
        glfwPollEvents(); int width,height; glfwGetWindowSize(w,&width,&height);
        glDisable(GL_SCISSOR_TEST); glClearColor(1,0,0,1); glClear(GL_COLOR_BUFFER_BIT);
        glEnable(GL_SCISSOR_TEST); glScissor(0,height/2,width,height-height/2);
        glClearColor(0,0,1,1); glClear(GL_COLOR_BUFFER_BIT); glDisable(GL_SCISSOR_TEST);
        if(glGetError()!=GL_NO_ERROR) { fprintf(stderr,"DISPLAY_DRAW_ERROR\n");return 7; }
        glfwSwapBuffers(w);
        int values[5]; glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING,&values[0]);
        glGetIntegerv(GL_PACK_ROW_LENGTH,&values[1]); glGetIntegerv(GL_PACK_SKIP_ROWS,&values[2]);
        glGetIntegerv(GL_PACK_SKIP_PIXELS,&values[3]); glGetIntegerv(GL_PACK_ALIGNMENT,&values[4]);
        if(values[0]!=(int)pack||values[1]!=17||values[2]!=2||values[3]!=3||values[4]!=8||glGetError()!=GL_NO_ERROR) {
            fprintf(stderr,"DISPLAY_STATE_RESTORE=failed\n");return 6;
        }
        frames++;
        if(!duration) { struct timespec pause={0,20000000}; nanosleep(&pause,NULL); }
    }
    fprintf(stderr,"DISPLAY_PROBE_FRAMES=%d\nDISPLAY_PROBE_SECONDS=%.6f\n",frames,glfwGetTime()-started);
    fprintf(stderr,"DISPLAY_STATE_RESTORE=passed\n");
    glDeleteBuffers(1,&pack); glfwDestroyWindow(w); glfwTerminate(); return 0;
}
