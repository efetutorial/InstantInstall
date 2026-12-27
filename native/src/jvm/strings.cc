module;

#include <stdexcept>
#include <string>
#include <vector>
#include <jni.h>

module modinjector.strings;

import modinjector.errors;
import modinjector.handles;

std::string ToString(JNIEnv *env, jstring string) {
    if (!string) throw std::invalid_argument("A string is null");
    std::string value(env->GetStringUTFLength(string) + 1, '\0'); // GetStringUTFRegion may write the final zero
    env->GetStringUTFRegion(string, 0, env->GetStringLength(string), value.data());
    CheckJava(env);
    value.pop_back();
    return value;
}

std::vector<std::string> ToStrings(JNIEnv *env, jobjectArray array) {
    std::vector<std::string> result;
    for (jsize i = 0; i < env->GetArrayLength(array); i++) {
        LocalRef<jstring> string(env, env->GetObjectArrayElement(array, i));
        result.push_back(ToString(env, string));
    }
    return result;
}
