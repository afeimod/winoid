/* The local ARM64 GLES stream. Values are little-endian fixed-width fields. */
#include <stdint.h>
#include <stddef.h>
#include <stdlib.h>
#include <limits.h>
#include <GLES2/gl2.h>
#define WIRE_MAX (32u*1024u*1024u)
static size_t integer_count(GLenum name){
    switch(name){
    case GL_VIEWPORT:case GL_SCISSOR_BOX:case GL_COLOR_WRITEMASK:case GL_COLOR_CLEAR_VALUE:case GL_BLEND_COLOR:return 4;
    case GL_DEPTH_RANGE:case GL_MAX_VIEWPORT_DIMS:case GL_ALIASED_LINE_WIDTH_RANGE:case GL_ALIASED_POINT_SIZE_RANGE:return 2;
    case GL_COMPRESSED_TEXTURE_FORMATS:case GL_SHADER_BINARY_FORMATS:return 0;
    default:return 1;
    }
}
static size_t pixel_bytes(int width,int height,GLenum format,GLenum type,int alignment){
    if(width<0||height<0||width>4096||height>4096)wire_fail();
    if(!width||!height)return 0;
    unsigned channels=format==GL_RGBA?4:format==GL_RGB?3:format==GL_LUMINANCE_ALPHA?2:format==GL_LUMINANCE||format==GL_ALPHA?1:0;
    unsigned bpp=type==GL_UNSIGNED_BYTE?channels:type==GL_UNSIGNED_SHORT_5_6_5||type==GL_UNSIGNED_SHORT_4_4_4_4||type==GL_UNSIGNED_SHORT_5_5_5_1?2:0;
    if(!bpp||!channels||(alignment!=1&&alignment!=2&&alignment!=4&&alignment!=8))wire_fail();
    size_t row=(size_t)width*bpp;
    size_t stride=(row+alignment-1)&~(size_t)(alignment-1);
    size_t total=stride*(height-1)+row;
    if(total>WIRE_MAX)wire_fail();
    return total;
}
