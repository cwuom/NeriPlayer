#include "dsp/neri_dsp_pcm.h"
#include "spatial/neri_spatial_analyzer.h"
#include "spatial/neri_spatial_head.h"
#include "spatial/neri_spatial_renderer.h"
#include "spatial/neri_spatial_takes.h"

#include <jni.h>

#include <algorithm>
#include <array>
#include <memory>
#include <new>
#include <optional>
#include <utility>
#include <vector>

namespace {

using neri::dsp::bytesPerSample;
using neri::dsp::readPcmSample;
using neri::dsp::ScopedDenormalFlush;
using neri::dsp::writePcmSample;
using neri::spatial::besideEar;
using neri::spatial::kFineBands;
using neri::spatial::kMeasuredParts;
using neri::spatial::kTakeRate;
using neri::spatial::kTakes;
using neri::spatial::kTunedParts;
using neri::spatial::makeTakes;
using neri::spatial::measuredEars;
using neri::spatial::MeasuredEars;
using neri::spatial::Room;
using neri::spatial::SharesNet;
using neri::spatial::SpatialAnalyzer;
using neri::spatial::SpatialMap;
using neri::spatial::SpatialRenderer;
using neri::spatial::Taste;
using neri::spatial::wavOf;

constexpr int kStereo = 2;

/** 分析的一侧：网络跟着它一起载入，算完一首就都放掉 */
struct Analysis {
    Analysis(double sampleRate, int lanes) : core(sampleRate, net, lanes) {}

    SharesNet net;
    SpatialAnalyzer core;
    std::array<std::vector<float>, kStereo> sides;
};

/** 播放的一侧：缓冲都在创建时备好，播放中不再分配内存 */
struct Rendering {
    /** map 是空的时候左右原样铺开。系统的空间音频自己会加房间声，所以分清是交给它还是直接给耳朵 */
    Rendering(std::shared_ptr<const SpatialMap> map, double sampleRate, int maxFrames, Room room)
        : core(map ? SpatialRenderer(std::move(map), sampleRate, maxFrames, room) : SpatialRenderer(sampleRate, maxFrames, room)), maxFrames(maxFrames),
          left(static_cast<size_t>(maxFrames)), right(static_cast<size_t>(maxFrames)), out(static_cast<size_t>(maxFrames) * static_cast<size_t>(core.channels())) {}

    SpatialRenderer core;
    int maxFrames;
    std::vector<float> left, right, out;
};

Analysis* analysisFrom(jlong handle) { return reinterpret_cast<Analysis*>(handle); }

Rendering* renderingFrom(jlong handle) { return reinterpret_cast<Rendering*>(handle); }

using Placement = std::shared_ptr<const SpatialMap>;

Placement* placementFrom(jlong handle) { return reinterpret_cast<Placement*>(handle); }

/** 数据损坏，或者不是这一版算法算的时候返回空 */
Placement decodePlacement(JNIEnv* env, jbyteArray map) {
    std::vector<uint8_t> data(static_cast<size_t>(env->GetArrayLength(map)));
    env->GetByteArrayRegion(map, 0, static_cast<jsize>(data.size()), reinterpret_cast<jbyte*>(data.data()));
    return SpatialMap::decode(data.data(), data.size());
}

/** 直接缓冲里从 offset 开始至少还有 bytes 个字节时返回它的地址，否则返回空 */
uint8_t* bytesAt(JNIEnv* env, jobject buffer, jint offset, jlong bytes) {
    if (buffer == nullptr || offset < 0) {
        return nullptr;
    }
    auto* data = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    return data != nullptr && env->GetDirectBufferCapacity(buffer) - offset >= bytes ? data + offset : nullptr;
}

} // namespace

/** 用 lanes 个线程算。采样率不支持、网络文件损坏或者内存不够时返回 0 */
extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeAnalysisCreate(
    JNIEnv* env,
    jclass /*clazz*/,
    jint sampleRate,
    jbyteArray network,
    jint lanes
) {
    if (network == nullptr) {
        return 0;
    }
    try {
        std::vector<uint8_t> file(static_cast<size_t>(env->GetArrayLength(network)));
        env->GetByteArrayRegion(network, 0, static_cast<jsize>(file.size()), reinterpret_cast<jbyte*>(file.data()));
        auto analysis = std::make_unique<Analysis>(sampleRate, lanes);
        const bool usable = analysis->core.valid() && analysis->net.load(file.data(), file.size());
        return usable ? reinterpret_cast<jlong>(analysis.release()) : 0;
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
    jfloatArray left,
    jfloatArray right,
    jint frames
) {
    auto* analysis = analysisFrom(handle);
    if (analysis == nullptr || left == nullptr || right == nullptr || frames <= 0 || env->GetArrayLength(left) < frames || env->GetArrayLength(right) < frames) {
        return JNI_FALSE;
    }
    try {
        const std::array<jfloatArray, kStereo> arrays{left, right};
        for (size_t channel = 0; channel < arrays.size(); ++channel) {
            analysis->sides[channel].resize(static_cast<size_t>(frames));
            env->GetFloatArrayRegion(arrays[channel], 0, frames, analysis->sides[channel].data());
        }
        analysis->core.push(analysis->sides[0].data(), analysis->sides[1].data(), frames);
        return JNI_TRUE;
    } catch (const std::bad_alloc&) {
        return JNI_FALSE;
    }
}

/** 没有声音，或者 mayContinue 中途返回假时返回空 */
extern "C"
JNIEXPORT jbyteArray JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeAnalysisFinish(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jobject mayContinue
) {
    auto* analysis = analysisFrom(handle);
    if (analysis == nullptr || mayContinue == nullptr) {
        return nullptr;
    }
    const jclass supplier = env->GetObjectClass(mayContinue);
    const jmethodID ask = env->GetMethodID(supplier, "getAsBoolean", "()Z");
    env->DeleteLocalRef(supplier);
    if (ask == nullptr) {
        return nullptr;
    }
    try {
        // 只在这条线上问，env 不会被别的线程用到；问的时候抛出的异常留给 Kotlin
        const auto keepGoing = [&] { return env->CallBooleanMethod(mayContinue, ask) == JNI_TRUE && env->ExceptionCheck() == JNI_FALSE; };
        const std::vector<uint8_t> data = analysis->core.finish(keepGoing);
        if (data.empty() || env->ExceptionCheck() == JNI_TRUE) {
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

/** map 是空的时候左右原样铺开。forEars 时出来的就是左右耳两个声道，否则是 5.1。采样率不支持或者内存不够时返回 0，数据不能用时返回 -1 */
extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererCreate(
    JNIEnv* env,
    jclass /*clazz*/,
    jbyteArray map,
    jint sampleRate,
    jint maxFrames,
    jboolean forEars
) {
    if (maxFrames <= 0) {
        return 0;
    }
    try {
        Placement decoded;
        if (map != nullptr) {
            decoded = decodePlacement(env, map);
            if (decoded == nullptr) {
                // 和 SpatialNativeBridge.UNREADABLE_MAP 一致；只有这种情况才值得把数据删掉重算
                return -1;
            }
        }
        auto rendering = std::make_unique<Rendering>(std::move(decoded), sampleRate, maxFrames, forEars == JNI_TRUE ? Room::kOwn : Room::kFromSystem);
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

/** 读好一份摆法；数据不能用或者内存不够时返回 0 */
extern "C"
JNIEXPORT jlong JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativePlacementOpen(JNIEnv* env, jclass /*clazz*/, jbyteArray map) {
    if (map == nullptr) {
        return 0;
    }
    try {
        auto placement = std::make_unique<Placement>(decodePlacement(env, map));
        return *placement != nullptr ? reinterpret_cast<jlong>(placement.release()) : 0;
    } catch (const std::bad_alloc&) {
        return 0;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativePlacementRelease(JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    delete placementFrom(handle);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativePlacementIsWide(JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
    const auto* placement = placementFrom(handle);
    return placement != nullptr && (*placement)->recipe().plain ? JNI_TRUE : JNI_FALSE;
}

/** 在播放线程上调用，不分配内存 */
extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererPlace(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle,
    jlong placement
) {
    auto* rendering = renderingFrom(handle);
    const auto* ready = placementFrom(placement);
    return rendering != nullptr && ready != nullptr && rendering->core.place(*ready) ? JNI_TRUE : JNI_FALSE;
}

/** 换一套个人设置；values 的顺序和 SpatialTaste.values 一致 */
extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererSeason(JNIEnv* env, jclass /*clazz*/, jlong handle, jfloatArray values) {
    std::array<jfloat, 16> from{};
    auto* rendering = renderingFrom(handle);
    if (rendering == nullptr || values == nullptr || env->GetArrayLength(values) != static_cast<jsize>(from.size())) {
        return;
    }
    env->GetFloatArrayRegion(values, 0, static_cast<jsize>(from.size()), from.data());
    Taste taste;
    taste.way = from[0] == 1.0f ? Taste::Way::kPlaced : from[0] == 2.0f ? Taste::Way::kPlain : Taste::Way::kAuto;
    taste.calibrate = from[1] != 0.0f;
    const std::array<float Taste::*, 14> parts{&Taste::voice, &Taste::drums, &Taste::bass, &Taste::others, &Taste::low, &Taste::high,
                                               &Taste::centre, &Taste::behind, &Taste::drumsBehind, &Taste::open, &Taste::tone, &Taste::balance, &Taste::room, &Taste::head};
    for (size_t i = 0; i < parts.size(); ++i) {
        taste.*parts[i] = from[i + 2];
    }
    rendering->core.season(taste);
}

namespace {

std::optional<MeasuredEars> earsFrom(JNIEnv* env, jfloatArray ears) {
    std::array<jfloat, static_cast<size_t>(kFineBands) * kMeasuredParts + kTunedParts> values{};
    const jsize count = ears == nullptr ? 0 : env->GetArrayLength(ears);
    if (count <= 0 || count > static_cast<jsize>(values.size())) {
        return std::nullopt;
    }
    env->GetFloatArrayRegion(ears, 0, count, values.data());
    return measuredEars(values.data(), static_cast<size_t>(count));
}

} // namespace

/** 接着的耳机校准过的结果；空的或者不认得，就当没校准过 */
extern "C"
JNIEXPORT void JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeRendererHear(JNIEnv* env, jclass /*clazz*/, jlong handle, jfloatArray ears) {
    if (auto* rendering = renderingFrom(handle)) {
        rendering->core.hear(earsFrom(env, ears));
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeEarsUsable(JNIEnv* env, jclass /*clazz*/, jfloatArray ears) {
    return earsFrom(env, ears).has_value() ? JNI_TRUE : JNI_FALSE;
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

/** 从缓冲开头写起，各声道交错；返回写了多少帧，参数不对时返回负数 */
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
    uint8_t* target = bytesAt(env, output, 0, static_cast<jlong>(count) * rendering->core.channels() * sampleBytes);
    if (target == nullptr) {
        return -1;
    }
    const int written = rendering->core.pull(rendering->out.data(), count);
    const int samples = written * rendering->core.channels();
    for (int sample = 0; sample < samples; ++sample) {
        writePcmSample(encoding, target, rendering->out[static_cast<size_t>(sample)]);
        target += sampleBytes;
    }
    return written;
}

/** 依次是原始立体声、摆好位置的、再加房间反射的三个 WAV 文件；参数不对、没有声音或者内存不够时返回空 */
extern "C"
JNIEXPORT jobjectArray JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeTakes(
    JNIEnv* env,
    jclass /*clazz*/,
    jbyteArray map,
    jfloatArray stereo,
    jint frames,
    jint sampleRate,
    jdouble songSeconds,
    jdouble leadSeconds
) {
    if (map == nullptr || stereo == nullptr || frames <= 0 || env->GetArrayLength(stereo) / kStereo < frames) {
        return nullptr;
    }
    try {
        std::vector<float> sound(static_cast<size_t>(frames) * kStereo);
        env->GetFloatArrayRegion(stereo, 0, static_cast<jsize>(sound.size()), sound.data());
        const auto takes = makeTakes(decodePlacement(env, map), sound.data(), frames, sampleRate, songSeconds, leadSeconds);
        const jclass bytes = env->FindClass("[B");
        if (!takes || bytes == nullptr) {
            return nullptr;
        }
        const jobjectArray files = env->NewObjectArray(kTakes, bytes, nullptr);
        for (int take = 0; files != nullptr && take < kTakes; ++take) {
            const auto wav = wavOf((*takes)[static_cast<size_t>(take)], kTakeRate);
            const jbyteArray file = env->NewByteArray(static_cast<jsize>(wav.size()));
            if (file == nullptr) {
                return nullptr;
            }
            env->SetByteArrayRegion(file, 0, static_cast<jsize>(wav.size()), reinterpret_cast<const jbyte*>(wav.data()));
            env->SetObjectArrayElement(files, take, file);
            env->DeleteLocalRef(file);
        }
        return files;
    } catch (const std::bad_alloc&) {
        return nullptr;
    }
}

extern "C"
JNIEXPORT jfloatArray JNICALL
Java_moe_ouom_neriplayer_core_player_spatial_SpatialNativeBridge_nativeBesideEar(JNIEnv* env, jclass /*clazz*/, jdouble size, jint frames, jint sampleRate) {
    try {
        const auto sound = besideEar(size, frames, sampleRate);
        const jfloatArray out = sound.empty() ? nullptr : env->NewFloatArray(static_cast<jsize>(sound.size()));
        if (out != nullptr) {
            env->SetFloatArrayRegion(out, 0, static_cast<jsize>(sound.size()), sound.data());
        }
        return out;
    } catch (const std::bad_alloc&) {
        return nullptr;
    }
}
