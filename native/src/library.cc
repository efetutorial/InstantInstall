#include <exception>
#include <jni.h>

import modinjector.core;
import modinjector.environment;

// Loaded with System.load by a mod that contains the core itself
extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *, void *) {
    try {
        ConnectToJvm();
        EnableJvmti();
        ConnectCore();
        return JNI_VERSION_1_6;
    } catch (const std::exception &error) {
        if (env && !env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/UnsatisfiedLinkError"), error.what());
        return JNI_ERR;
    }
}
