module;

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <functional>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_set>
#include <utility>
#include <vector>
#include <jni.h>
#include <jvmti.h>
#include <jvmticmlr.h>

module modinjector.class_hooks;

import modinjector.class_file;
import modinjector.environment;
import modinjector.errors;
import modinjector.handles;
import modinjector.opened_classes;
import modinjector.redefinition;
import modinjector.strings;
import modinjector.virtual_methods;

static thread_local bool rewriting = false;
// The class file up to the constant pool: magic (4 bytes), minor and major version (2 + 2), number of constants (2), JVMS 4.1
static constexpr size_t CONSTANT_COUNT_OFFSET = 8, CONSTANTS_OFFSET = 10;

static NameSet watchedNames, watchedMentions, watchedCreated; // guarded by watchLock
static std::vector<std::pair<std::string, std::string>> watchedFields;
static std::mutex watchLock; // class loading must not wait for a redefinition
static jclass rewriterClass = nullptr;
static jmethodID rewriteMethod = nullptr;

static bool IsWatched(std::string_view bytes) {
    const auto strings = ClassNames(U2(bytes.data() + CONSTANT_COUNT_OFFSET), bytes.substr(CONSTANTS_OFFSET), true);
    std::lock_guard lock(watchLock);
    return MentionsAny(strings, watchedNames) || MentionsAny(strings, watchedMentions) || MentionsAny(strings, watchedCreated) || std::ranges::any_of(watchedFields, [&](auto &field) {
        return bytes.contains(field.first) && bytes.contains(field.second);
    });
}

// The new version of a class from GameRewriter.rewrite, nullptr when it has nothing to change
static jbyteArray Rewrite(JNIEnv *env, const unsigned char *data, jint len) {
    LocalRef<jbyteArray> bytes(env, env->NewByteArray(len));
    CheckJava(env);
    env->SetByteArrayRegion(bytes, 0, len, reinterpret_cast<const jbyte *>(data));
    jobject result = env->CallStaticObjectMethod(rewriterClass, rewriteMethod, (jbyteArray) bytes);
    CheckJava(env);
    return (jbyteArray) result;
}

static void JNICALL ClassLoadHook(jvmtiEnv *, JNIEnv *env, jclass redefined, jobject, const char *name, jobject, jint len,
                                  const unsigned char *data, jint *newLen, unsigned char **newData) {
    if (capturedClass && redefined) { // an unreadable class makes the JVM give up before it stops the game
        capturedClass->assign(data, data + len);
        Check(jvmti->Allocate(1, newData), "allocate a class");
        **newData = 0;
        *newLen = 1;
        return;
    }
    if (rewriting || !name || IsJvmInternal(name)) return;
    if (!IsWatched({reinterpret_cast<const char *>(data), (size_t) len})) return;

    ScopedValue guard(rewriting, true);
    try {
        LocalRef<jbyteArray> result(env, Rewrite(env, data, len));
        if (!result) return;
        const auto size = env->GetArrayLength(result);
        Check(jvmti->Allocate(size, newData), "allocate a class");
        env->GetByteArrayRegion(result, 0, size, reinterpret_cast<jbyte *>(*newData));
        *newLen = size;
    } catch (const JavaException &) { // the class stays as it was
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

// Methods that are part of any code compiled at the moment
static std::unordered_set<jmethodID> compiledMethods;
static std::mutex compiledLock; // the JVM reports fresh compilations from its own thread

static void JNICALL CompiledMethodHook(jvmtiEnv *, jmethodID method, jint, const void *, jint, const jvmtiAddrLocationMap *, const void *info) {
    std::lock_guard lock(compiledLock);
    compiledMethods.insert(method);
    for (auto record = static_cast<const jvmtiCompiledMethodLoadRecordHeader *>(info); record; record = record->next) {
        if (record->kind != JVMTI_CMLR_INLINE_INFO) continue;
        auto inlined = reinterpret_cast<const jvmtiCompiledMethodLoadInlineRecord *>(record);
        for (jint i = 0; i < inlined->numpcs; i++) {
            compiledMethods.insert(inlined->pcinfo[i].methods, inlined->pcinfo[i].methods + inlined->pcinfo[i].numstackframes);
        }
    }
}

void EnableHooks(JNIEnv *env, jclass rewriter) {
    rewriteMethod = env->GetStaticMethodID(rewriter, "rewrite", "([B)[B");
    CheckJava(env);
    rewriterClass = (jclass) env->NewGlobalRef(rewriter);
    jvmtiEventCallbacks callbacks = {};
    callbacks.ClassFileLoadHook = Guard<ClassLoadHook>::Call;
    callbacks.CompiledMethodLoad = Guard<CompiledMethodHook>::Call;
    callbacks.ClassPrepare = Guard<ClassPrepareHook>::Call;
    Check(jvmti->SetEventCallbacks(&callbacks, sizeof(callbacks)), "set event callbacks");
    Check(jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr), "watch class loading");
}

// Returns the names that were not there yet
static NameSet AddNew(NameSet &known, const std::vector<std::string> &names) {
    NameSet added;
    for (const auto &name : names) if (known.insert(name).second) added.insert(name);
    return added;
}

// Natives.watchClasses
void JNICALL WatchClasses(JNIEnv *env, jclass, jobjectArray types, jobjectArray methods, jobjectArray mentions, jobjectArray created) {
    NameSet addedTypes, addedMethods, addedMentions, addedCreated;
    {
        std::lock_guard lock(watchLock);
        addedTypes = AddNew(watchedNames, ToStrings(env, types));
        addedMethods = AddNew(watchedNames, ToStrings(env, methods));
        addedMentions = AddNew(watchedMentions, ToStrings(env, mentions));
        addedCreated = AddNew(watchedCreated, ToStrings(env, created));
    }
    RetransformMatching(env, [&](jclass clazz, jint constants, std::string_view pool) {
        const auto name = ClassName(clazz);
        if (IsJvmInternal(name)) return false;
        const auto strings = ClassNames(constants, pool, true);
        if (MentionsAny(strings, addedMethods) && IsPatched(env, clazz)) return true; // super calls
        if (MentionsAny(strings, addedMentions) || CreatesAny(constants, pool, addedCreated)) return true;
        if (!MentionsAny(strings, addedTypes)) return false;
        return addedTypes.contains(name.substr(0, name.find('$'))) || ChecksType(clazz, constants, pool, addedTypes);
    });
}

// Natives.watchField
void JNICALL WatchField(JNIEnv *env, jclass, jstring name, jstring desc) {
    std::pair<std::string, std::string> field = {Utf8Constant(ToString(env, name)), Utf8Constant(ToString(env, desc))};
    std::lock_guard lock(watchLock);
    watchedFields.push_back(field);
}

// Drops compiled code of the classes whose constant pool matches. The caller holds classesLock, so only one thread collects methods.
static void DropCompiled(JNIEnv *env, const std::function<bool(jclass, jint, std::string_view)> &filter) {
    Retransform(env, {rewriterClass}); // any redefinition cancels compilations that are still running
    {
        std::lock_guard lock(compiledLock);
        compiledMethods.clear();
    }
    Check(jvmti->SetEventNotificationMode(JVMTI_ENABLE, JVMTI_EVENT_COMPILED_METHOD_LOAD, nullptr), "watch compiled methods");
    const auto error = jvmti->GenerateEvents(JVMTI_EVENT_COMPILED_METHOD_LOAD);
    Check(jvmti->SetEventNotificationMode(JVMTI_DISABLE, JVMTI_EVENT_COMPILED_METHOD_LOAD, nullptr), "stop watching compiled methods");
    Check(error, "get compiled methods");
    std::unordered_set<jmethodID> compiled;
    {
        std::lock_guard lock(compiledLock);
        compiled.swap(compiledMethods);
    }
    RetransformMatching(env, [&](jclass clazz, jint constants, std::string_view pool) {
        return filter(clazz, constants, pool) && AnyMethod(clazz, false, [&](jmethodID method) { return compiled.contains(method); });
    });
}

// Natives.deoptimizeReaders
void JNICALL DeoptimizeReaders(JNIEnv *env, jclass, jobjectArray ownersAndNames) {
    std::lock_guard lock(classesLock);
    std::vector<std::string> fields = ToStrings(env, ownersAndNames);
    for (auto &constant : fields) constant = Utf8Constant(constant);
    if (!fields.empty()) {
        DropCompiled(env, [&](jclass, jint, std::string_view pool) {
            for (size_t i = 0; i + 1 < fields.size(); i += 2) if (pool.contains(fields[i]) && pool.contains(fields[i + 1])) return true;
            return false;
        });
    }

    NameSet stale; // code that still treats opened classes as final
    std::vector<jclass> opened;
    for (auto &entry : openedClasses) {
        if (entry.flags) opened.push_back(entry.clazz);
        if (!entry.isStale) continue;
        entry.isStale = false;
        stale.insert(ClassName(entry.clazz)); // descriptors count as well
    }
    if (stale.empty()) return;
    DropCompiled(env, [&](jclass clazz, jint constants, std::string_view pool) {
        return MentionsAny(ClassNames(constants, pool, true), stale) && !Contains(env, opened, clazz);
    });
}
