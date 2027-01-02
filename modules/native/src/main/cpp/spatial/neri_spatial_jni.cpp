#include "dsp/neri_dsp_pcm.h"
#include "spatial/neri_spatial_analyzer.h"
#include "spatial/neri_spatial_renderer.h"

#include <jni.h>

#include <algorithm>
#include <array>
#include <memory>
#include <new>
#include <utility>
#include <vector>

namespace {

using neri::dsp::bytesPerSample;
using neri::dsp::readPcmSample;
using neri::dsp::ScopedDenormalFlush;
using neri::dsp::writePcmSample;
using neri::spatial::SpatialAnalyzer;
using neri::spatial::SpatialMap;
using neri::spatial::SpatialRenderer;

constexpr int kStereo = 2;

/** 分析的一侧：原曲和人声都是立体声交错的浮点，拆成四路再交给核心 */
struct Analysis {
    explicit Analysis(double sampleRate) : core(sampleRate) {}

    SpatialAnalyzer core;
    std::array<std::vector<float>, 2> interleaved;
    std::array<std::vector<float>, 4> parts;
};

/** 播放的一侧：缓冲都在创建时备好，播放中不再分配内存 */
struct Rendering {
    Rendering(std::shared_ptr<const SpatialMap> map, double sampleRate, int maxFrames)
        : core(std::move(map), sampleRate, maxFrames), maxFrames(maxFrames), left(static_cast<size_t>(maxFrames)), right(static_cast<size_t>(maxFrames)),
          out(static_cast<size_t>(maxFrames) * SpatialRenderer::kChannels) {}

    SpatialRenderer core;
    int maxFrames;
    std::vector<float> left, right, out;
};

Analysis* analysisFrom(jlong handle) { return reinterpret_cast<Analysis*>(handle); }

Rendering* renderingFrom(jlong handle) { return reinterpret_cast<Rendering*>(handle); }

/** 直接缓冲里从 offset 开始至少还有 bytes 个字节时返回它的地址，否则返回空 */
uint8_t* bytesAt(JNIEnv* env, jobject buffer, jint offset, jlong bytes) {
    if (buffer == nullptr || offset < 0) {
        return nullptr;
    }
    auto* data = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    return data != nullptr && env->GetDirectBufferCapacity(buffer) - offset >= bytes ? data + offset : nullptr;
}

} // namespace

extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeAnalysisCreate(JNIEnv* /*env*/, jclass /*clazz*/, jint sampleRate) {
    try {
        auto analysis = std::make_unique<Analysis>(sampleRate);
        return analysis->core.valid() ? reinterpret_cast<jlong>(analysis.release()) : 0;
    } catch (const std::bad_alloc&) {
        return 0;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeAnalysisRelease(JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    delete analysisFrom(handle);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeAnalysisPush(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jfloatArray mix,
    jfloatArray voice,
    jint offsetFrames,
    jint frames
) {
    auto* analysis = analysisFrom(handle);
    const jsize from = offsetFrames * kStereo;
    const jsize samples = frames * kStereo;
    if (analysis == nullptr || offsetFrames < 0 || frames <= 0 || mix == nullptr || voice == nullptr ||
        env->GetArrayLength(mix) - from < samples || env->GetArrayLength(voice) - from < samples) {
        return JNI_FALSE;
    }
    try {
        const std::array<jfloatArray, 2> arrays{mix, voice};
        for (size_t source = 0; source < arrays.size(); ++source) {
            auto& data = analysis->interleaved[source];
            data.resize(static_cast<size_t>(samples));
            env->GetFloatArrayRegion(arrays[source], from, samples, data.data());
            for (size_t channel = 0; channel < kStereo; ++channel) {
                auto& part = analysis->parts[source * kStereo + channel];
                part.resize(static_cast<size_t>(frames));
                for (size_t frame = 0; frame < part.size(); ++frame) {
                    part[frame] = data[frame * kStereo + channel];
                }
            }
        }
        const auto& parts = analysis->parts;
        analysis->core.push(parts[0].data(), parts[1].data(), parts[2].data(), parts[3].data(), frames);
        return JNI_TRUE;
    } catch (const std::bad_alloc&) {
        return JNI_FALSE;
    }
}

/** 没有一格数据时返回空；[keeps] 的第一个元素写入这首歌值不值得用 */
extern "C"
JNIEXPORT jbyteArray JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeAnalysisFinish(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jbooleanArray keeps
) {
    auto* analysis = analysisFrom(handle);
    if (analysis == nullptr || keeps == nullptr || env->GetArrayLength(keeps) < 1) {
        return nullptr;
    }
    try {
        const std::vector<uint8_t> data = analysis->core.finish();
        const auto verdict = static_cast<jboolean>(analysis->core.quality().keepsTheSong());
        env->SetBooleanArrayRegion(keeps, 0, 1, &verdict);
        if (data.empty()) {
            return nullptr;
        }
        const auto size = static_cast<jsize>(data.size());
        jbyteArray result = env->NewByteArray(size);
        if (result != nullptr) {
            env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(data.data()));
        }
        return result;
    } catch (const std::bad_alloc&) {
        return nullptr;
    }
}

/** 摆法数据损坏、不是这一版算法算的，或者内存不够时返回 0 */
extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererCreate(
    JNIEnv* env,
    jclass /*clazz*/,
    jbyteArray map,
    jint sampleRate,
    jint maxFrames
) {
    if (map == nullptr || maxFrames <= 0) {
        return 0;
    }
    try {
        std::vector<uint8_t> data(static_cast<size_t>(env->GetArrayLength(map)));
        env->GetByteArrayRegion(map, 0, static_cast<jsize>(data.size()), reinterpret_cast<jbyte*>(data.data()));
        auto decoded = SpatialMap::decode(data.data(), data.size());
        if (decoded == nullptr) {
            // 和 SpatialNativeBridge.UNREADABLE_MAP 一致；只有这种情况才值得把数据删掉重算
            return -1;
        }
        auto rendering = std::make_unique<Rendering>(std::move(decoded), sampleRate, maxFrames);
        return rendering->core.valid() ? reinterpret_cast<jlong>(rendering.release()) : 0;
    } catch (const std::bad_alloc&) {
        return 0;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererRelease(JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    delete renderingFrom(handle);
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererStart(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle,
    jdouble songSeconds
) {
    if (auto* rendering = renderingFrom(handle)) {
        rendering->core.start(songSeconds);
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererFits(JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    const auto* rendering = renderingFrom(handle);
    return rendering != nullptr && rendering->core.fits() ? JNI_TRUE : JNI_FALSE;
}

/** 返回收下的帧数，可能比给的少；参数不对时返回负数 */
extern "C"
JNIEXPORT jint JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererPush(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jobject input,
    jint offset,
    jint frames,
    jint encoding
) {
    auto* rendering = renderingFrom(handle);
    const int sampleBytes = bytesPerSample(encoding);
    if (rendering == nullptr || sampleBytes == 0 || frames < 0) {
        return -1;
    }
    const uint8_t* source = bytesAt(env, input, offset, static_cast<jlong>(frames) * kStereo * sampleBytes);
    if (source == nullptr) {
        return -1;
    }
    const ScopedDenormalFlush flush;
    const int count = std::min(frames, rendering->maxFrames);
    for (int frame = 0; frame < count; ++frame) {
        rendering->left[static_cast<size_t>(frame)] = readPcmSample(encoding, source);
        rendering->right[static_cast<size_t>(frame)] = readPcmSample(encoding, source + sampleBytes);
        source += kStereo * sampleBytes;
    }
    return rendering->core.push(rendering->left.data(), rendering->right.data(), count);
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererFinish(JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    if (auto* rendering = renderingFrom(handle)) {
        const ScopedDenormalFlush flush;
        rendering->core.finish();
    }
}

/** 从缓冲开头写起，六声道交错；返回写了多少帧，参数不对时返回负数 */
extern "C"
JNIEXPORT jint JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererPull(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jobject output,
    jint frames,
    jint encoding
) {
    auto* rendering = renderingFrom(handle);
    const int sampleBytes = bytesPerSample(encoding);
    if (rendering == nullptr || sampleBytes == 0 || frames < 0) {
        return -1;
    }
    const int count = std::min(frames, rendering->maxFrames);
    uint8_t* target = bytesAt(env, output, 0, static_cast<jlong>(count) * SpatialRenderer::kChannels * sampleBytes);
    if (target == nullptr) {
        return -1;
    }
    const int written = rendering->core.pull(rendering->out.data(), count);
    const int samples = written * SpatialRenderer::kChannels;
    for (int sample = 0; sample < samples; ++sample) {
        writePcmSample(encoding, target, rendering->out[static_cast<size_t>(sample)]);
        target += sampleBytes;
    }
    return written;
}
