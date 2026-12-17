#include "vocalsep/neri_vocalsep_stft.h"

#include <jni.h>

#include <new>
#include <vector>

namespace {

using neri::vocalsep::StftLayout;
using neri::vocalsep::WindowCodec;

/**
 * 前后处理器加上一份 PCM 中转区
 * 一次 FFT 要几十毫秒，期间不能用 GetPrimitiveArrayCritical 占着 Java 数组，
 * 否则垃圾回收要一直等，连带卡住播放线程；拷贝 2 MB 的代价可以忽略
 */
struct Session {
    explicit Session(const StftLayout& layout)
        : codec(layout), pcm(codec.valid() ? static_cast<size_t>(codec.windowFrames()) * neri::vocalsep::kChannels : 0) {}

    jsize samples() const { return static_cast<jsize>(pcm.size()); }

    WindowCodec codec;
    std::vector<float> pcm;
};

Session* sessionFrom(jlong handle) {
    return reinterpret_cast<Session*>(handle);
}

// 频谱缓冲由 Java 侧以 float 视图传入，容量按 float 个数计
float* spectrumAddress(JNIEnv* env, jobject buffer, const WindowCodec& codec) {
    if (buffer == nullptr) {
        return nullptr;
    }
    auto* data = static_cast<float*>(env->GetDirectBufferAddress(buffer));
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    if (data == nullptr || capacity < static_cast<jlong>(codec.spectrumSize())) {
        return nullptr;
    }
    return data;
}

bool holdsWindow(JNIEnv* env, jfloatArray pcm, const Session& session) {
    return pcm != nullptr && env->GetArrayLength(pcm) >= session.samples();
}

} // namespace

extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_karaoke_engine_VocalWindowNativeBridge_nativeCreate(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jint fftSize,
    jint hop,
    jint bins,
    jint frames
) {
    StftLayout layout;
    layout.fftSize = fftSize;
    layout.hop = hop;
    layout.bins = bins;
    layout.frames = frames;
    try {
        auto* session = new Session(layout);
        if (!session->codec.valid()) {
            delete session;
            return 0;
        }
        return reinterpret_cast<jlong>(session);
    } catch (const std::bad_alloc&) {
        return 0;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_karaoke_engine_VocalWindowNativeBridge_nativeRelease(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    delete sessionFrom(handle);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_karaoke_engine_VocalWindowNativeBridge_nativeAnalyze(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jfloatArray pcm,
    jfloat gain,
    jobject spectrum
) {
    Session* session = sessionFrom(handle);
    if (session == nullptr || !holdsWindow(env, pcm, *session)) {
        return JNI_FALSE;
    }
    float* target = spectrumAddress(env, spectrum, session->codec);
    if (target == nullptr) {
        return JNI_FALSE;
    }
    env->GetFloatArrayRegion(pcm, 0, session->samples(), session->pcm.data());
    session->codec.analyze(session->pcm.data(), gain, target);
    return JNI_TRUE;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_karaoke_engine_VocalWindowNativeBridge_nativeSynthesize(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jobject spectrum,
    jfloat scale,
    jfloatArray pcm
) {
    Session* session = sessionFrom(handle);
    if (session == nullptr || !holdsWindow(env, pcm, *session)) {
        return JNI_FALSE;
    }
    const float* source = spectrumAddress(env, spectrum, session->codec);
    if (source == nullptr) {
        return JNI_FALSE;
    }
    session->codec.synthesize(source, scale, session->pcm.data());
    env->SetFloatArrayRegion(pcm, 0, session->samples(), session->pcm.data());
    return JNI_TRUE;
}
