# unit: parsers of HotSpot and class file data, without a JVM
add_executable(unit_tests unit.cc "${PROJECT_SOURCE_DIR}/src/hotspot/field_stream.cc")
target_sources(unit_tests PRIVATE FILE_SET CXX_MODULES BASE_DIRS "${PROJECT_SOURCE_DIR}/src" FILES "${PROJECT_SOURCE_DIR}/src/hotspot/field_stream.ixx")
target_include_directories(unit_tests PRIVATE "${JAVA_HOME}/include" "${JAVA_HOME}/include/${JNI_PLATFORM}")
add_test(NAME unit COMMAND unit_tests)

# jvm: the real library with a small Java part (java/core) is loaded into a JVM that looks like the game (java/game)
find_program(JAVAC_COMMAND javac HINTS "${JAVA_HOME}/bin" NO_DEFAULT_PATH REQUIRED)
set(GAME_CLASSES "${CMAKE_CURRENT_BINARY_DIR}/game")
set(CORE_CLASSES "${CMAKE_CURRENT_BINARY_DIR}/core")
set(STAMP "${CMAKE_CURRENT_BINARY_DIR}/classes.stamp")
set(NATIVES_JAVA "${PROJECT_SOURCE_DIR}/../core/src/main/java/modinjector/Natives.java")
file(GLOB GAME_JAVA CONFIGURE_DEPENDS java/game/game/*.java java/game/game/knot/*.java)
file(GLOB CORE_JAVA CONFIGURE_DEPENDS java/core/modinjector/*.java java/core/modinjector/redirect/*.java)
add_custom_command(
        OUTPUT "${STAMP}"
        COMMAND "${CMAKE_COMMAND}" -E rm -rf "${GAME_CLASSES}" "${CORE_CLASSES}"
        COMMAND "${JAVAC_COMMAND}" -d "${GAME_CLASSES}" ${GAME_JAVA}
        COMMAND "${JAVAC_COMMAND}" -cp "${GAME_CLASSES}" -d "${CORE_CLASSES}" ${CORE_JAVA} "${NATIVES_JAVA}"
        COMMAND "${CMAKE_COMMAND}" -E touch "${STAMP}"
        DEPENDS ${GAME_JAVA} ${CORE_JAVA} "${NATIVES_JAVA}"
        VERBATIM
)
add_custom_target(test_classes ALL DEPENDS "${STAMP}")
add_test(NAME jvm COMMAND "${JAVA_COMMAND}" -Xcheck:jni -cp "${GAME_CLASSES}" game.Main "$<TARGET_FILE:modinjector_core>" "${CORE_CLASSES}")
set_tests_properties(jvm PROPERTIES TIMEOUT 180)
