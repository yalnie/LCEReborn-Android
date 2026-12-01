#include "platform/pc/GlApi.hpp"

#include "platform/pc/Log.hpp"

static const Logger sLog("OpenGL");

#include <stdio.h>

namespace Gl
{
#define LCE_GL_DEFINE(returnType, name, parameters) name##Function name = NULL;
LCE_GL_FUNCTIONS(LCE_GL_DEFINE)
LCE_GL_OPTIONAL_FUNCTIONS(LCE_GL_DEFINE)
#undef LCE_GL_DEFINE

#if defined(__ANDROID__)
typedef void(LCE_GL_APIENTRY* ClearDepthfFunction)(GLfloat depth);
static ClearDepthfFunction sClearDepthf = NULL;

static void LCE_GL_APIENTRY ClearDepthShim(GLdouble depth)
{
    if (sClearDepthf != NULL)
        sClearDepthf(static_cast<GLfloat>(depth));
}

static void LCE_GL_APIENTRY TexImage1DShim(GLenum, GLint, GLint, GLsizei, GLint, GLenum, GLenum, const void*)
{
}
#endif

bool LoadFunctions(void* (*getProcAddress)(const char* name))
{
    bool bComplete = true;

#define LCE_GL_LOAD(returnType, name, parameters)                                                                      \
    name = reinterpret_cast<name##Function>(getProcAddress("gl" #name));
    LCE_GL_FUNCTIONS(LCE_GL_LOAD)
#undef LCE_GL_LOAD

#if defined(__ANDROID__)
    if (ClearDepth == NULL)
    {
        sClearDepthf = reinterpret_cast<ClearDepthfFunction>(getProcAddress("glClearDepthf"));
        if (sClearDepthf != NULL)
            ClearDepth = &ClearDepthShim;
    }
    if (TexImage1D == NULL)
        TexImage1D = &TexImage1DShim;
#endif

#define LCE_GL_CHECK(returnType, name, parameters)                                                                     \
    if (name == NULL)                                                                                                  \
    {                                                                                                                  \
        LOG_ERROR(sLog, "OpenGL function gl%s is unavailable", #name);                                                 \
        bComplete = false;                                                                                             \
    }
    LCE_GL_FUNCTIONS(LCE_GL_CHECK)
#undef LCE_GL_CHECK

#define LCE_GL_LOAD_OPTIONAL(returnType, name, parameters)                                                             \
    name = reinterpret_cast<name##Function>(getProcAddress("gl" #name));
    LCE_GL_OPTIONAL_FUNCTIONS(LCE_GL_LOAD_OPTIONAL)
#undef LCE_GL_LOAD_OPTIONAL

    return bComplete;
}
}
