module;

#include <cstddef>
#include <jni.h>
#include <windows.h>

module modinjector.platform;

void *JvmSymbol(const char *name) {
    return reinterpret_cast<void *>(GetProcAddress(GetModuleHandleW(L"jvm.dll"), name));
}

bool ReadSafely(const char *address, void *result, size_t size) {
    return ReadProcessMemory(GetCurrentProcess(), address, result, size, nullptr);
}

bool IsWritable(const void *address) {
    MEMORY_BASIC_INFORMATION memory = {};
    return VirtualQuery(address, &memory, sizeof(memory))
           && (memory.Protect & (PAGE_READWRITE | PAGE_WRITECOPY | PAGE_EXECUTE_READWRITE));
}
