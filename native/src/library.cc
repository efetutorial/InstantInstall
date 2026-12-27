#include <exception>
#include <jni.h>

import modinjector.core;
import modinjector.environment;
import modinjector.errors;

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *jvm, void *) {
    JNIEnv *env = nullptr;
    if (jvm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    try {
        EnableJvmti(jvm);
        ConnectCore(env);
        return JNI_VERSION_1_6;
    } catch (const std::exception &error) {
        ThrowInJava(env, error.what());
        return JNI_ERR;
    }
}
