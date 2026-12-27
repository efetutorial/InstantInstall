module;

#include <jni.h>

export module modinjector.class_hooks;

export {
    void EnableHooks(JNIEnv *env, jclass rewriter); // the class with GameRewriter.rewrite

    void JNICALL WatchClasses(JNIEnv *env, jclass, jobjectArray types, jobjectArray methods, jobjectArray mentions, jobjectArray created);
    void JNICALL WatchField(JNIEnv *env, jclass, jstring name, jstring desc);
    void JNICALL DeoptimizeReaders(JNIEnv *env, jclass, jobjectArray ownersAndNames);
}
