module;

#include <iterator>
#include <stdexcept>
#include <string>
#include <jni.h>
#include <jvmti.h>

module modinjector.core;

import modinjector.class_hooks;
import modinjector.environment;
import modinjector.errors;
import modinjector.fields;
import modinjector.handles;
import modinjector.opened_classes;
import modinjector.redefinition;
import modinjector.virtual_methods;

static void CheckException(const char *message) {
    if (!env->ExceptionCheck()) return;
    env->ExceptionDescribe();
    env->ExceptionClear();
    throw std::runtime_error(message);
}

static jclass LoadOwnClass(const char *name) {
    jclass result = LoadClass(name);
    if (!result) throw std::runtime_error(std::string("There is no class ") + name);
    return result;
}

static void RegisterNatives() {
    JNINativeMethod natives[] = {
        {(char *) "redefineClasses", (char *) "([Ljava/lang/Class;[[B)[Ljava/lang/String;", (void *) Guard<RedefineClasses>::Call},
        {(char *) "loadedBytes", (char *) "(Ljava/lang/Class;)[B", (void *) Guard<ClassBytes>::Call},
        {(char *) "setField", (char *) "(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/Object;)V", (void *) Guard<SetField>::Call},
        {(char *) "deoptimizeReaders", (char *) "([Ljava/lang/String;)V", (void *) Guard<DeoptimizeReaders>::Call},
        {(char *) "trustedLookup", (char *) "()Ljava/lang/invoke/MethodHandles$Lookup;", (void *) Guard<TrustedLookup>::Call},
        {(char *) "openClass", (char *) "(Ljava/lang/Class;I[Ljava/lang/String;)Z", (void *) Guard<OpenClass>::Call},
        {(char *) "openField", (char *) "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Z", (void *) Guard<OpenField>::Call},
        {(char *) "openConstructor", (char *) "(Ljava/lang/Class;Ljava/lang/reflect/Constructor;)Z", (void *) Guard<OpenConstructor>::Call},
        {(char *) "patchVirtual", (char *) "(Ljava/lang/Class;Ljava/lang/Class;Ljava/lang/reflect/Method;Ljava/lang/Class;Ljava/lang/reflect/Method;)Z", (void *) Guard<PatchVirtual>::Call},
        {(char *) "watchClasses", (char *) "([Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;)V", (void *) Guard<WatchClasses>::Call},
        {(char *) "watchField", (char *) "(Ljava/lang/String;Ljava/lang/String;)V", (void *) Guard<WatchField>::Call},
    };
    if (env->RegisterNatives(LoadOwnClass("modinjector.Natives"), natives, std::size(natives)) != JNI_OK) {
        CheckException("Failed to register natives");
        throw std::runtime_error("Failed to register natives");
    }
}

void ConnectCore() {
    RegisterNatives();
    EnableHooks(LoadOwnClass("modinjector.redirect.GameRewriter"));
}
