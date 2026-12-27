module;

#include <jni.h>
#include <jvmti.h>

export module modinjector.environment;

export {
    extern jvmtiEnv *jvmti;

    void EnableJvmti(JavaVM *jvm); // throws std::runtime_error with a message for the user
}
