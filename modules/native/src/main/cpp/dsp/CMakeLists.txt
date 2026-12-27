add_library(neri_dsp_android OBJECT neri_dsp_jni.cpp neri_dsp_chain_jni.cpp)
neri_configure_owned_native_target(neri_dsp_android)
# 效果链的 JNI 要登记崩溃处理，头文件在 crash/
target_include_directories(neri_dsp_android PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/..")
target_link_libraries(neri_dsp_android PRIVATE neri_dsp_core)
