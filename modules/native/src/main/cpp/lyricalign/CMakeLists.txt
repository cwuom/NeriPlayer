add_library(
    neri_lyricalign_core
    STATIC
    neri_lyricalign_ctc.cpp
    neri_lyricalign_mel.cpp
    neri_lyricalign_pron.cpp
    neri_lyricalign_resampler.cpp
    neri_lyricalign_session.cpp
    neri_lyricalign_song.cpp
    neri_lyricalign_words.cpp
)
neri_configure_owned_native_target(neri_lyricalign_core)
# 对齐要在几万帧乘几千个状态上做动态规划，Debug 构建也按速度优化，并让内层循环被向量化
target_compile_options(neri_lyricalign_core PRIVATE -O3)
target_include_directories(neri_lyricalign_core PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/..")
target_link_libraries(neri_lyricalign_core PRIVATE neri_vocalsep_core)

if(ANDROID)
    add_library(neri_lyricalign_android OBJECT neri_lyricalign_jni.cpp)
    neri_configure_owned_native_target(neri_lyricalign_android)
    target_link_libraries(neri_lyricalign_android PRIVATE neri_lyricalign_core)
endif()
