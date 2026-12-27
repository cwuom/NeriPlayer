# 音效引擎、歌词对齐和人声分离的频谱部分与 iOS、桌面端共用，源码在子模块里
get_filename_component(
    NERI_CORE_NATIVE
    "${CMAKE_CURRENT_LIST_DIR}/../../../../../../np-submodule/NeriPlayer-Core/native"
    ABSOLUTE
)
if(NOT EXISTS "${NERI_CORE_NATIVE}/CMakeLists.txt")
    message(FATAL_ERROR "np-submodule/NeriPlayer-Core is empty. Run: git submodule update --init --recursive")
endif()
add_subdirectory("${NERI_CORE_NATIVE}" neri_core)
