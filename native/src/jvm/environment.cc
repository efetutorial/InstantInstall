module;

#include <stdexcept>
#include <jni.h>
#include <jvmti.h>

module modinjector.environment;

jvmtiEnv *jvmti = nullptr;

void EnableJvmti(JavaVM *jvm) {
    if (jvm->GetEnv(reinterpret_cast<void **>(&jvmti), JVMTI_VERSION_1_2) != JNI_OK) throw std::runtime_error("Failed to get JVMTI");

    jvmtiCapabilities capabilities = {};
    capabilities.can_redefine_classes = 1;
    capabilities.can_retransform_classes = 1;
    capabilities.can_redefine_any_class = 1;
    capabilities.can_get_constant_pool = 1;
    capabilities.can_get_bytecodes = 1;
    capabilities.can_generate_compiled_method_load_events = 1;
    if (jvmti->AddCapabilities(&capabilities) != JVMTI_ERROR_NONE) throw std::runtime_error("This JVM does not allow changing loaded classes");
}
