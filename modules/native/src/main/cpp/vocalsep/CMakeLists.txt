add_library(
    neri_vocalsep_core
    STATIC
    neri_vocalsep_fft.cpp
    neri_vocalsep_stft.cpp
)
neri_configure_owned_native_target(neri_vocalsep_core)
# 每个推理窗口要做上千次 FFT，Debug 构建也按速度优化，并让蝶形循环被向量化
target_compile_options(neri_vocalsep_core PRIVATE -O3)
target_include_directories(neri_vocalsep_core PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/..")

if(ANDROID)
    add_library(neri_vocalsep_android OBJECT neri_vocalsep_jni.cpp)
    neri_configure_owned_native_target(neri_vocalsep_android)
    target_link_libraries(neri_vocalsep_android PRIVATE neri_vocalsep_core)
endif()
