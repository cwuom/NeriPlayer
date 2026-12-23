# 上游：https://github.com/quickjs-ng/quickjs，v0.18.0（d7215b0ad3fc2c562e8317fd9bca058fd4863804）
# 只收入引擎本体。quickjs-libc 提供文件、进程和 worker 访问，沙箱不需要，刻意不带进来
add_library(neri_quickjs STATIC quickjs.c libregexp.c libunicode.c dtoa.c)
set_target_properties(neri_quickjs PROPERTIES
    POSITION_INDEPENDENT_CODE ON
    C_STANDARD 11
    C_EXTENSIONS ON
)
target_include_directories(neri_quickjs SYSTEM PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}")
target_compile_definitions(neri_quickjs PRIVATE QUICKJS_NG_BUILD _GNU_SOURCE)
target_compile_options(neri_quickjs PRIVATE
    -w
    -funsigned-char
    -ffunction-sections
    -fdata-sections
    "$<$<NOT:$<CONFIG:Debug>>:-O2>"
)
