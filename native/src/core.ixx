module;

#include <jni.h>

export module modinjector.core;

// The Java part of the injector, its classes must be available to the game already. Throws std::runtime_error
export void ConnectCore(JNIEnv *env);
