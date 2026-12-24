#include "crash/native_crash_work.h"
#include "dsp/neri_dsp_chain.h"

#include <android/log.h>
#include <jni.h>
#include <unistd.h>

#include <new>

#define LOG_TAG "NeriDspChain"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

// 句柄就是指针，不查表也不加锁：引擎只归播放线程，效果链同一时刻只有一个主人，由 Kotlin 侧保证
namespace {

using neri::dsp::ChainEngine;
using neri::dsp::ChainProgram;

constexpr int kLayoutLength = neri::dsp::kChainMaxNodes * neri::dsp::kChainNodeStride;
constexpr int kStatsLength = 4;

template <typename T>
T* fromHandle(jlong handle) {
    return reinterpret_cast<T*>(static_cast<intptr_t>(handle));
}

template <typename T>
jlong toHandle(T* pointer) {
    return static_cast<jlong>(reinterpret_cast<intptr_t>(pointer));
}

// 把 Kotlin 的数组抄到栈上，返回环节数，长度不对时返回 0
int copyLayout(JNIEnv* env, jfloatArray source, float (&target)[kLayoutLength]) {
    if (source == nullptr) return 0;
    const jsize length = env->GetArrayLength(source);
    if (length <= 0 || length > kLayoutLength || length % neri::dsp::kChainNodeStride != 0) return 0;
    env->GetFloatArrayRegion(source, 0, length, target);
    return env->ExceptionCheck() ? 0 : length / neri::dsp::kChainNodeStride;
}

uint8_t* directAddress(JNIEnv* env, jobject buffer, jint offset, jint size) {
    if (buffer == nullptr || offset < 0 || size < 0) return nullptr;
    auto* data = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    if (data == nullptr || static_cast<jlong>(offset) + size > capacity) return nullptr;
    return data + offset;
}

} // namespace

extern "C"
JNIEXPORT jint JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeLayout(JNIEnv* /*env*/, jclass /*clazz*/) {
    return static_cast<jint>(neri::dsp::ChainNodeKind::Count) |
        (neri::dsp::kChainNodeStride << 8) |
        (neri::dsp::kChainMaxNodes << 16);
}

extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeBuild(
    JNIEnv* env,
    jclass /*clazz*/,
    jfloatArray layout,
    jint sampleRate,
    jint channelCount
) {
    float values[kLayoutLength];
    const int nodes = copyLayout(env, layout, values);
    if (nodes == 0) return 0;
    try {
        return toHandle(ChainProgram::build(values, nodes, sampleRate, channelCount).release());
    } catch (const std::bad_alloc&) {
        LOGW("build failed: out of memory nodes=%d sampleRate=%d channels=%d", nodes, sampleRate, channelCount);
        return 0;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeFree(JNIEnv* /*env*/, jclass /*clazz*/, jlong program) {
    delete fromHandle<ChainProgram>(program);
}

extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeCreate(JNIEnv* /*env*/, jclass /*clazz*/) {
    return toHandle(new (std::nothrow) ChainEngine());
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeRelease(JNIEnv* /*env*/, jclass /*clazz*/, jlong engine) {
    delete fromHandle<ChainEngine>(engine);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeConfigure(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong engine,
    jint sampleRate,
    jint channelCount,
    jint encoding
) {
    return fromHandle<ChainEngine>(engine)->configure(sampleRate, channelCount, encoding) ? JNI_TRUE : JNI_FALSE;
}

// 返回真表示引擎收下了，此后调用方不能再碰 program
extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeInstall(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong engine,
    jlong program,
    jboolean smooth
) {
    std::unique_ptr<ChainProgram> next(fromHandle<ChainProgram>(program));
    if (fromHandle<ChainEngine>(engine)->install(next, smooth == JNI_TRUE)) return JNI_TRUE;
    // 没收下就还给调用方，不能在这里释放
    static_cast<void>(next.release());
    return JNI_FALSE;
}

extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeTakeRetired(JNIEnv* /*env*/, jclass /*clazz*/, jlong engine) {
    return toHandle(fromHandle<ChainEngine>(engine)->takeRetired().release());
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeSetParams(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong engine,
    jfloatArray layout
) {
    float values[kLayoutLength];
    const int nodes = copyLayout(env, layout, values);
    return nodes > 0 && fromHandle<ChainEngine>(engine)->setParams(values, nodes) ? JNI_TRUE : JNI_FALSE;
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeReset(JNIEnv* /*env*/, jclass /*clazz*/, jlong engine) {
    fromHandle<ChainEngine>(engine)->reset();
}

extern "C"
JNIEXPORT jint JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeProcess(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong engine,
    jobject input,
    jint inputOffset,
    jobject output,
    jint outputOffset,
    jint size
) {
    const uint8_t* source = directAddress(env, input, inputOffset, size);
    uint8_t* target = directAddress(env, output, outputOffset, size);
    if (source == nullptr || target == nullptr) return -1;
    const neri::crash::ModSoundWork work(gettid());
    return fromHandle<ChainEngine>(engine)->process(source, target, static_cast<size_t>(size));
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_audio_chain_AudioChainNativeBridge_nativeReadStats(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong engine,
    jlongArray output
) {
    const neri::dsp::ChainStats stats = fromHandle<ChainEngine>(engine)->takeStats();
    const jlong values[kStatsLength] = {
        stats.processedFrames,
        stats.cpuNanos,
        static_cast<jlong>(std::lround(stats.limiterReductionDb * 100.0f)),
        stats.recoveries,
    };
    env->SetLongArrayRegion(output, 0, kStatsLength, values);
}
