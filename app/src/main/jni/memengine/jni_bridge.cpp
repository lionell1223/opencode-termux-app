// language: C++, file: jni_bridge.cpp, target: Android NDK
// Thin JNI surface for libmemengine.so. Primary agent path is the CLI binary.
#include <jni.h>
#include <string>
#include "memengine.h"

extern int mem_main(int argc, char** argv);

extern "C" JNIEXPORT jstring JNICALL
Java_dev_opencode_termux_MemEngine_nativeExec(
        JNIEnv* env, jclass, jobjectArray jargs) {
    int argc = env->GetArrayLength(jargs);
    std::vector<std::string> storage(argc);
    std::vector<char*> argv(argc + 1);
    argv[0] = const_cast<char*>("mem");
    for (int i = 0; i < argc; i++) {
        jstring js = (jstring)env->GetObjectArrayElement(jargs, i);
        const char* utf = env->GetStringUTFChars(js, nullptr);
        storage[i] = utf ? utf : "";
        if (utf) env->ReleaseStringUTFChars(js, utf);
        argv[i + 1] = const_cast<char*>(storage[i].c_str());
        env->DeleteLocalRef(js);
    }
    // Capture stdout is non-trivial here; for now return a status marker.
    // Production path uses the standalone `mem` binary in PATH.
    int rc = mem_main(argc + 1, argv.data());
    return env->NewStringUTF(rc == 0 ? "{\"ok\":true}" : "{\"ok\":false}");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_opencode_termux_MemEngine_nativeAttach(
        JNIEnv* env, jclass, jint pid, jstring jmode) {
    const char* mode = env->GetStringUTFChars(jmode, nullptr);
    std::string error;
    memengine::AttachMode m =
        (mode && std::string(mode) == "virtual")
            ? memengine::AttachMode::VIRTUAL
            : memengine::AttachMode::ROOT;
    bool ok = memengine::attach(pid, m, error);
    if (mode) env->ReleaseStringUTFChars(jmode, mode);
    return ok ? JNI_TRUE : JNI_FALSE;
}
