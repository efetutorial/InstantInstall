module;

#include <iterator>
#include <jni.h>
#include <jvmti.h>

module modinjector.core;

import modinjector.class_hooks;
import modinjector.errors;
import modinjector.fields;
import modinjector.handles;
import modinjector.opened_classes;
import modinjector.redefinition;
import modinjector.virtual_methods;

static void RegisterNatives(JNIEnv *env) {
    JNINativeMethod natives[] = {
        {(char *) "redefineClasses", (char *) "([Ljava/lang/Class;[[B)V", (void *) Guard<RedefineClasses>::Call},
        {(char *) "loadedBytes", (char *) "(Ljava/lang/Class;)[B", (void *) Guard<ClassBytes>::Call},
        {(char *) "setField", (char *) "(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/Object;)V", (void *) Guard<SetField>::Call},
        {(char *) "deoptimizeReaders", (char *) "([Ljava/lang/String;)V", (void *) Guard<DeoptimizeReaders>::Call},
        {(char *) "trustedLookup", (char *) "()Ljava/lang/invoke/MethodHandles$Lookup;", (void *) Guard<TrustedLookup>::Call},
        {(char *) "openClass", (char *) "(Ljava/lang/Class;I[Ljava/lang/String;)Z", (void *) Guard<OpenClass>::Call},
        {(char *) "openField", (char *) "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Z", (void *) Guard<OpenField>::Call},
        {(char *) "openConstructor", (char *) "(Ljava/lang/Class;Ljava/lang/reflect/Constructor;)Z", (void *) Guard<OpenConstructor>::Call},
        {(char *) "patchVirtual", (char *) "(Ljava/lang/Class;Ljava/lang/Class;Ljava/lang/reflect/Method;Ljava/lang/Class;Ljava/lang/reflect/Method;)Z", (void *) Guard<PatchVirtual>::Call},
        {(char *) "watchClasses", (char *) "([Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;)V", (void *) Guard<WatchClasses>::Call},
        {(char *) "watchField", (char *) "(Ljava/lang/String;Ljava/lang/String;)V", (void *) Guard<WatchField>::Call},
    };
    LocalRef<jclass> clazz(env, env->FindClass("modinjector/Natives")); // the class loader of the class that has called System.load
    CheckJava(env);
    env->RegisterNatives(clazz, natives, std::size(natives));
    CheckJava(env);
}

void ConnectCore(JNIEnv *env) {
    RegisterNatives(env);
    LocalRef<jclass> rewriter(env, env->FindClass("modinjector/redirect/GameRewriter"));
    CheckJava(env);
    EnableHooks(env, rewriter);
}
