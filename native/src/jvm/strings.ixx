module;

#include <string>
#include <vector>
#include <jni.h>

export module modinjector.strings;

// Strings of Java in C++. Both throw when a string is null
export {
    std::string ToString(JNIEnv *env, jstring string);
    std::vector<std::string> ToStrings(JNIEnv *env, jobjectArray array);
}
