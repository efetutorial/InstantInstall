module;

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <functional>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <unordered_set>
#include <vector>
#include <classfile_constants.h>
#include <jni.h>
#include <jvmti.h>

module modinjector.class_file;

import modinjector.environment;
import modinjector.errors;
import modinjector.handles;

bool IsJvmInternal(std::string_view name) {
    return name.starts_with("java/lang/") || name.starts_with("jdk/") || name.starts_with("sun/");
}

uint16_t U2(const char *data) {
    return (uint8_t) data[0] << 8 | (uint8_t) data[1];
}

// Entries of the constant pool by their index, each one starts with its tag (JVMS 4.4)
static std::vector<const char *> Entries(jint constants, std::string_view pool) {
    std::vector<const char *> entries(constants);
    const auto *entry = pool.data();
    for (jint i = 1; i < constants; i++) {
        entries[i] = entry;
        int size = 4; // bytes after the tag, 4 in most entries
        switch (*entry) {
            case JVM_CONSTANT_Utf8: size = 2 + U2(entry + 1); break;
            case JVM_CONSTANT_Long: case JVM_CONSTANT_Double: size = 8; i++; break; // takes two indexes
            case JVM_CONSTANT_Class: case JVM_CONSTANT_String: case JVM_CONSTANT_MethodType: case JVM_CONSTANT_Module: case JVM_CONSTANT_Package: size = 2; break;
            case JVM_CONSTANT_MethodHandle: size = 3; break;
        }
        entry += 1 + size;
    }
    return entries;
}

static std::string_view Utf8(const char *entry) {
    return {entry + 3, U2(entry + 1)};
}

// Class names (or all strings) by their index in the constant pool
std::vector<std::string_view> ClassNames(jint constants, std::string_view pool, bool allStrings) {
    const auto entries = Entries(constants, pool);
    std::vector<std::string_view> names(constants);
    for (jint i = 1; i < constants; i++) {
        if (!entries[i]) continue; // the second index of a long or double
        if (allStrings && *entries[i] == JVM_CONSTANT_Utf8) names[i] = Utf8(entries[i]);
        if (!allStrings && *entries[i] == JVM_CONSTANT_Class) names[i] = Utf8(entries[U2(entries[i] + 1)]);
    }
    return names;
}

bool CreatesAny(jint constants, std::string_view pool, const NameSet &types) {
    if (types.empty()) return false;
    const auto entries = Entries(constants, pool);
    return std::ranges::any_of(entries, [&](const char *entry) {
        if (!entry || *entry != JVM_CONSTANT_Methodref) return false;
        const auto *owner = entries[U2(entry + 1)], *nameAndType = entries[U2(entry + 3)];
        return Utf8(entries[U2(nameAndType + 1)]) == "<init>" && types.contains(Utf8(entries[U2(owner + 1)]));
    });
}

// CONSTANT_Utf8_info
std::string Utf8Constant(const std::string &value) {
    return std::string{(char) JVM_CONSTANT_Utf8, (char) (value.size() >> 8), (char) value.size()} + value;
}

bool MentionsAny(const std::vector<std::string_view> &strings, const NameSet &names) {
    if (names.empty()) return false;
    return std::ranges::any_of(strings, [&](std::string_view string) {
        if (names.contains(string)) return true;
        for (size_t end; (end = string.find(';')) != std::string_view::npos; string.remove_prefix(end + 1)) { // (ILpackage/Name;Ljava/util/List<Lpackage/Name;>;)V
            const auto type = string.substr(0, end);
            const auto start = type.find('L', type.rfind('<') + 1);
            if (start != std::string_view::npos && names.contains(type.substr(start + 1))) return true;
        }
        return false;
    });
}

std::optional<ConstantPool> ReadConstantPool(jclass clazz) {
    ConstantPool pool = {};
    if (jvmti->GetConstantPool(clazz, &pool.count, &pool.size, std::out_ptr(pool.bytes)) != JVMTI_ERROR_NONE) return std::nullopt;
    return pool;
}

std::string ClassName(jclass clazz) {
    JvmtiMemory<char> signature; // Lpackage/Name;
    Check(jvmti->GetClassSignature(clazz, std::out_ptr(signature), nullptr), "get the name of a class");
    const auto view = std::string_view(signature.get());
    return std::string(view.starts_with('L') ? view.substr(1, view.size() - 2) : view);
}

std::vector<LocalRef<jclass>> LoadedClasses(JNIEnv *env) {
    jint count = 0;
    JvmtiMemory<jclass> classes;
    Check(jvmti->GetLoadedClasses(&count, std::out_ptr(classes)), "get loaded classes");
    std::vector<LocalRef<jclass>> result;
    result.reserve(count);
    for (jint i = 0; i < count; i++) result.emplace_back(env, classes[i]);
    return result;
}

bool Contains(JNIEnv *env, const std::vector<jclass> &classes, jclass clazz) {
    return std::ranges::any_of(classes, [&](jclass other) { return env->IsSameObject(other, clazz); });
}

bool AnyMethod(jclass clazz, bool ifNotLinked, const std::function<bool(jmethodID)> &test) {
    jint count = 0;
    JvmtiMemory<jmethodID> methods;
    if (jvmti->GetClassMethods(clazz, &count, std::out_ptr(methods)) != JVMTI_ERROR_NONE) return ifNotLinked;
    return std::any_of(methods.get(), methods.get() + count, test);
}

// Is there instanceof or checkcast for one of the names (operands may look like opcodes, an extra match is harmless)
bool ChecksType(jclass clazz, jint constants, std::string_view pool, const NameSet &names) {
    const auto classNames = ClassNames(constants, pool);
    return AnyMethod(clazz, true, [&](jmethodID method) {
        jint length = 0;
        JvmtiMemory<unsigned char> code;
        if (jvmti->GetBytecodes(method, &length, std::out_ptr(code)) != JVMTI_ERROR_NONE) return false; // abstract or native
        for (jint i = 0; i + 2 < length; i++) {
            if (code[i] != JVM_OPC_checkcast && code[i] != JVM_OPC_instanceof) continue;
            const auto index = U2(reinterpret_cast<const char *>(&code[i + 1]));
            if (index < constants && names.contains(classNames[index])) return true;
        }
        return false;
    });
}
