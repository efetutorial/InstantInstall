cmake_minimum_required(VERSION 3.28)
project(modinjector CXX)

set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_CXX_SCAN_FOR_MODULES ON)

if (NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
    set(CMAKE_BUILD_TYPE Release)
endif ()

set(JAVA_HOME "$ENV{JAVA_HOME}" CACHE PATH "JDK 17 or newer")
option(MODINJECTOR_TESTS "Build tests" OFF)

find_program(JAVA_COMMAND java HINTS "${JAVA_HOME}/bin" NO_DEFAULT_PATH)
if (NOT JAVA_COMMAND OR NOT EXISTS "${JAVA_HOME}/include/jvmti.h")
    message(FATAL_ERROR "No JDK in \"${JAVA_HOME}\", set JAVA_HOME or pass -DJAVA_HOME=...")
endif ()

if (WIN32)
    set(PLATFORM_SOURCE platform/windows.cc)
    set(JNI_PLATFORM win32)
elseif (APPLE)
    set(PLATFORM_SOURCE platform/macos.cc)
    set(JNI_PLATFORM darwin)
elseif (CMAKE_SYSTEM_NAME MATCHES "Linux|Android")
    set(PLATFORM_SOURCE platform/linux.cc)
    set(JNI_PLATFORM linux)
else ()
    message(FATAL_ERROR "Only Windows, Linux, Android and macOS are supported")
endif ()

# Access to JVMTI and HotSpot for the Java part
set(MODULES
        core
        classes/class_file classes/class_hooks classes/fields classes/redefinition
        hotspot/field_stream hotspot/hotspot hotspot/opened_classes hotspot/virtual_methods
        jvm/environment jvm/errors jvm/strings
)
list(TRANSFORM MODULES PREPEND "${CMAKE_CURRENT_SOURCE_DIR}/src/")
list(TRANSFORM MODULES APPEND .cc OUTPUT_VARIABLE SOURCES)
list(TRANSFORM MODULES APPEND .ixx OUTPUT_VARIABLE INTERFACES)
add_library(modinjector_core SHARED ${SOURCES} "${CMAKE_CURRENT_SOURCE_DIR}/src/library.cc" "${CMAKE_CURRENT_SOURCE_DIR}/src/${PLATFORM_SOURCE}")
target_sources(modinjector_core PRIVATE FILE_SET CXX_MODULES BASE_DIRS "${CMAKE_CURRENT_SOURCE_DIR}/src" FILES
        ${INTERFACES}
        "${CMAKE_CURRENT_SOURCE_DIR}/src/jvm/handles.ixx"
        "${CMAKE_CURRENT_SOURCE_DIR}/src/platform/platform.ixx"
)
target_include_directories(modinjector_core PRIVATE "${JAVA_HOME}/include" "${JAVA_HOME}/include/${JNI_PLATFORM}")

if (WIN32)
    if (MINGW)
        set_target_properties(modinjector_core PROPERTIES PREFIX "") # Java looks for names without "lib" on Windows
        target_link_options(modinjector_core PRIVATE -static)
    endif ()
else ()
    set_target_properties(modinjector_core PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)
    target_link_libraries(modinjector_core PRIVATE ${CMAKE_DL_LIBS})
    if (CMAKE_CXX_COMPILER_ID STREQUAL "GNU") # players may have only an older library of GCC
        target_link_options(modinjector_core PRIVATE -static-libstdc++ -static-libgcc)
    endif ()
    if (APPLE)
        target_link_options(modinjector_core PRIVATE "-Wl,-exported_symbol,_JNI_OnLoad")
    else ()
        target_link_options(modinjector_core PRIVATE -Wl,--exclude-libs,ALL -Wl,--strip-debug)
    endif ()
endif ()

if (MODINJECTOR_TESTS)
    enable_testing()
    add_subdirectory(tests)
endif ()
