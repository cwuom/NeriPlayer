cmake_minimum_required(VERSION 3.22.1)

project(neri_mod LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

add_subdirectory(third_party/quickjs)

# 单独成库：只有模组的隔离进程会加载它，主进程和 lib_neri.so 都不受影响
add_library(neri_mod SHARED script_engine.cpp script_jni.cpp)
target_link_libraries(neri_mod PRIVATE neri_quickjs)
target_compile_options(neri_mod PRIVATE
    -Wall
    -Wextra
    -Werror
    -ffunction-sections
    -fdata-sections
    "$<$<NOT:$<CONFIG:Debug>>:-O2>"
)

if(ANDROID)
    set(MOD_EXPORTS "${CMAKE_CURRENT_SOURCE_DIR}/cmake/ModExports.map")
    set_property(TARGET neri_mod APPEND PROPERTY LINK_DEPENDS "${MOD_EXPORTS}")
    target_link_options(neri_mod PRIVATE
        "-Wl,--version-script=${MOD_EXPORTS}"
        -Wl,-z,max-page-size=16384
        "$<$<NOT:$<CONFIG:Debug>>:-Wl,--gc-sections>"
    )
else()
    # 主机构建只给 JVM 单元测试加载，见 build.gradle.kts 的 buildHostScriptEngine
    find_package(JNI REQUIRED)
    target_include_directories(neri_mod PRIVATE ${JNI_INCLUDE_DIRS})
endif()
