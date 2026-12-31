/* Headless Minecraft error messages belong in the Winoid launch log.
 * Other JNI symbols remain available through the original TinyFD dependency. */
#include <jni.h>
#include <stdint.h>
#include <stdio.h>

JNIEXPORT jint JNICALL
Java_org_lwjgl_util_tinyfd_TinyFileDialogs_ntinyfd_1messageBox(
    JNIEnv *env, jclass type, jlong title, jlong message,
    jlong dialog, jlong icon, jint defaultButton)
{
    (void)env; (void)type; (void)dialog; (void)icon; (void)defaultButton;
    fprintf(stderr, "WINOID_DIALOG_TITLE=%.*s\nWINOID_DIALOG_MESSAGE=%.*s\n",
            1024, title ? (const char *)(intptr_t)title : "",
            8192, message ? (const char *)(intptr_t)message : "");
    fflush(stderr);
    /* Never approve a destructive confirmation without a user interaction. */
    return 0;
}
