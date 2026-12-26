module;

#include <jni.h>

export module modinjector.core;

// The Java part of the injector. All of these throw std::runtime_error
export {
    void CheckException(const char *message);
    jclass LoadOwnClass(const char *name);
    void ConnectCore(); // its classes must be available to the game already
}
