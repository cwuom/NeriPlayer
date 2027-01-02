cmake_minimum_required(VERSION 3.22.1)

project(neri_dsp_host_tests LANGUAGES CXX)

include(CTest)
find_package(Threads REQUIRED)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(
    DSP_TEST_SANITIZER
    "none"
    CACHE STRING
    "Host sanitizer profile: none or asan-ubsan"
)
set_property(CACHE DSP_TEST_SANITIZER PROPERTY STRINGS none asan-ubsan)

get_filename_component(NERI_CPP_ROOT "${CMAKE_CURRENT_LIST_DIR}/../.." REALPATH)
include("${NERI_CPP_ROOT}/cmake/NeriNativeCompileOptions.cmake")

# 共用部分的测试跟着子模块走，这里按安卓固定的那个提交再跑一遍
set(NERI_CORE_TESTS ON)
set(NERI_CORE_WERROR ON)
set(NERI_CORE_SANITIZER "${DSP_TEST_SANITIZER}")
include("${NERI_CPP_ROOT}/cmake/NeriCoreSources.cmake")

set(NERI_DSP_TEST_COMPILE_OPTIONS -UNDEBUG)
set(NERI_DSP_TEST_LINK_OPTIONS)
if(DSP_TEST_SANITIZER STREQUAL "asan-ubsan")
    set(NERI_DSP_SANITIZER_FLAGS -fsanitize=address,undefined -fno-omit-frame-pointer -fno-sanitize-recover=all)
    list(APPEND NERI_DSP_TEST_COMPILE_OPTIONS ${NERI_DSP_SANITIZER_FLAGS})
    list(APPEND NERI_DSP_TEST_LINK_OPTIONS ${NERI_DSP_SANITIZER_FLAGS})
elseif(NOT DSP_TEST_SANITIZER STREQUAL "none")
    message(FATAL_ERROR "Unknown DSP_TEST_SANITIZER=${DSP_TEST_SANITIZER}")
endif()

foreach(crash_test neri_crash_signal_test neri_crash_backtrace_test)
    add_executable(${crash_test} ${crash_test}.cpp)
    neri_configure_owned_native_target(${crash_test})
    target_compile_options(${crash_test} PRIVATE ${NERI_DSP_TEST_COMPILE_OPTIONS})
    target_link_options(${crash_test} PRIVATE ${NERI_DSP_TEST_LINK_OPTIONS})
    target_link_libraries(${crash_test} PRIVATE Threads::Threads ${CMAKE_DL_LIBS})
    add_test(NAME ${crash_test} COMMAND ${crash_test})
    set_tests_properties(${crash_test} PROPERTIES TIMEOUT 120)
endforeach()
# dladdr 只认动态符号表，测试要按函数名核对
set_target_properties(neri_crash_backtrace_test PROPERTIES ENABLE_EXPORTS ON)
