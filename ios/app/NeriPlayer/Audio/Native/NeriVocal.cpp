#include "NeriVocal.h"

#include "vocalsep/neri_vocalsep_stft.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <memory>
#include <vector>

using neri::vocalsep::StftLayout;
using neri::vocalsep::WindowCodec;

namespace {

constexpr int kFrames = 768;
constexpr int kMaskFrames = kFrames / 2;
constexpr int kBins = 1024;
constexpr int kPlanes = 4;
constexpr int kTrainedFft = 2048;

using half = __fp16;

} // namespace

// ---- 前后处理 ----

struct NeriVocalCodec {
    explicit NeriVocalCodec(const StftLayout &layout) : codec(layout) {}

    WindowCodec codec;
    std::vector<int32_t> bands;
    std::vector<float> gammas;
    /// 每个频点被几个频带覆盖，取倒数
    std::vector<float> inverse;
    std::vector<float> spectrum;
    std::vector<float> mask;
    std::vector<float> energy;
    float scale = 1;
    float gain = 1;
};

NeriVocalCodec *neri_vocal_codec_create(int sampleRate, const int32_t *bands, int bandCount, const float *gammas) {
    StftLayout layout;
    layout.bins = kBins;
    layout.frames = kFrames;
    // 网络只认每个频点多少赫兹、相邻两帧隔多少毫秒，48 kHz 按比例放大就不用重采样
    if (sampleRate == 44100) {
        layout.fftSize = kTrainedFft;
        layout.hop = 441;
    } else if (sampleRate == 48000) {
        layout.fftSize = 2240;
        layout.hop = 480;
    } else {
        return nullptr;
    }
    auto codec = std::make_unique<NeriVocalCodec>(layout);
    if (!codec->codec.valid()) return nullptr;
    codec->scale = static_cast<float>(kTrainedFft) / static_cast<float>(layout.fftSize);
    codec->bands.assign(bands, bands + bandCount * 2);
    int width = 0;
    std::vector<int> covered(kBins + 1, 0);
    for (int i = 0; i < bandCount; ++i) {
        const int from = bands[2 * i], to = bands[2 * i + 1];
        if (from < 0 || to <= from || to > kBins + 1) return nullptr;
        width += kPlanes * (to - from);
        for (int bin = from; bin < to; ++bin) ++covered[static_cast<size_t>(bin)];
    }
    codec->gammas.assign(gammas, gammas + width);
    codec->inverse.resize(kBins);
    for (int bin = 0; bin < kBins; ++bin) codec->inverse[static_cast<size_t>(bin)] = 1.0f / static_cast<float>(std::max(1, covered[static_cast<size_t>(bin)]));
    codec->spectrum.resize(codec->codec.spectrumSize());
    codec->mask.resize(static_cast<size_t>(kPlanes) * (kBins + 1) * kMaskFrames);
    codec->energy.resize(kFrames);
    return codec.release();
}

void neri_vocal_codec_destroy(NeriVocalCodec *codec) { delete codec; }

int neri_vocal_codec_window(const NeriVocalCodec *codec) { return codec->codec.windowFrames(); }

void neri_vocal_codec_analyze(NeriVocalCodec *codec, const float *stereo, int validFrames, uint16_t *features) {
    double sum = 0;
    const int samples = std::max(1, validFrames) * neri::vocalsep::kChannels;
    for (int i = 0; i < samples; ++i) sum += static_cast<double>(stereo[i]) * stereo[i];
    const float rms = static_cast<float>(std::sqrt(sum / samples));
    codec->gain = neri::vocalsep::kTargetRms / std::max(rms, neri::vocalsep::kRmsFloor) * codec->scale;
    codec->codec.analyze(stereo, codec->gain, codec->spectrum.data());

    auto *target = reinterpret_cast<half *>(features);
    const float *gamma = codec->gammas.data();
    float *energy = codec->energy.data();
    for (size_t band = 0; band < codec->bands.size(); band += 2) {
        const int from = codec->bands[band], bins = codec->bands[band + 1] - from;
        // 最高的那个频点（22.05 kHz）不在频谱里，按零处理
        const auto row = [&](int plane, int bin) -> const float * {
            return from + bin < kBins ? codec->spectrum.data() + (static_cast<size_t>(plane) * kBins + from + bin) * kFrames : nullptr;
        };
        std::fill_n(energy, kFrames, 0.0f);
        for (int plane = 0; plane < kPlanes; ++plane)
            for (int bin = 0; bin < bins; ++bin)
                if (const float *source = row(plane, bin))
                    for (int t = 0; t < kFrames; ++t) energy[t] += source[t] * source[t];
        const float count = static_cast<float>(kPlanes * bins);
        for (int t = 0; t < kFrames; ++t) energy[t] = 1.0f / std::sqrt(energy[t] / count + 1e-12f);
        for (int plane = 0; plane < kPlanes; ++plane) {
            for (int bin = 0; bin < bins; ++bin, target += kFrames) {
                const float weight = *gamma++;
                const float *source = row(plane, bin);
                if (source == nullptr) {
                    std::fill_n(target, kFrames, static_cast<half>(0));
                    continue;
                }
                for (int t = 0; t < kFrames; ++t) target[t] = static_cast<half>(source[t] * energy[t] * weight);
            }
        }
    }
}

void neri_vocal_codec_synthesize(NeriVocalCodec *codec, const uint16_t *masks, float *stereo) {
    const auto *source = reinterpret_cast<const half *>(masks);
    std::fill(codec->mask.begin(), codec->mask.end(), 0.0f);
    for (size_t band = 0; band < codec->bands.size(); band += 2) {
        const int from = codec->bands[band], bins = codec->bands[band + 1] - from;
        for (int plane = 0; plane < kPlanes; ++plane) {
            for (int bin = 0; bin < bins; ++bin, source += kMaskFrames) {
                float *target = codec->mask.data() + (static_cast<size_t>(plane) * (kBins + 1) + from + bin) * kMaskFrames;
                for (int t = 0; t < kMaskFrames; ++t) target[t] += static_cast<float>(source[t]);
            }
        }
    }
    // 掩码只有一半的帧率，每帧用两次，再和频谱做复数乘法
    for (int side = 0; side < 2; ++side) {
        for (int bin = 0; bin < kBins; ++bin) {
            const float weight = codec->inverse[static_cast<size_t>(bin)];
            const float *maskRe = codec->mask.data() + (static_cast<size_t>(side) * (kBins + 1) + bin) * kMaskFrames;
            const float *maskIm = codec->mask.data() + (static_cast<size_t>(side + 2) * (kBins + 1) + bin) * kMaskFrames;
            float *re = codec->spectrum.data() + (static_cast<size_t>(side) * kBins + bin) * kFrames;
            float *im = codec->spectrum.data() + (static_cast<size_t>(side + 2) * kBins + bin) * kFrames;
            for (int t = 0; t < kFrames; ++t) {
                const float a = maskRe[t / 2] * weight, b = maskIm[t / 2] * weight, x = re[t], y = im[t];
                re[t] = a * x - b * y;
                im[t] = a * y + b * x;
            }
        }
    }
    codec->codec.synthesize(codec->spectrum.data(), 1.0f / codec->gain, stereo);
}

struct NeriVoiceCodec {
    WindowCodec codec{StftLayout{}};
    std::vector<float> spectrum;
    float gain = 1;
};

NeriVoiceCodec *neri_voice_codec_create() {
    auto codec = std::make_unique<NeriVoiceCodec>();
    if (!codec->codec.valid()) return nullptr;
    codec->spectrum.resize(codec->codec.spectrumSize());
    return codec.release();
}

void neri_voice_codec_destroy(NeriVoiceCodec *codec) { delete codec; }

int neri_voice_codec_window(const NeriVoiceCodec *codec) { return codec->codec.windowFrames(); }

void neri_voice_codec_analyze(NeriVoiceCodec *codec, const float *stereo, uint16_t *spectrum) {
    codec->gain = codec->codec.loudnessGain(stereo);
    codec->codec.analyze(stereo, codec->gain, codec->spectrum.data());
    std::transform(codec->spectrum.begin(), codec->spectrum.end(), reinterpret_cast<half *>(spectrum), [](float value) { return static_cast<half>(value); });
}

void neri_voice_codec_synthesize(NeriVoiceCodec *codec, const uint16_t *voice, float *stereo) {
    const auto *source = reinterpret_cast<const half *>(voice);
    std::copy_n(source, codec->spectrum.size(), codec->spectrum.begin());
    codec->codec.synthesize(codec->spectrum.data(), 1.0f / codec->gain, stereo);
}

// ---- 高采样率的歌 ----

namespace {

/// 换算一个点时，两侧各用到这么多个低采样率的点
constexpr int kReach = 24;
constexpr double kKaiserBeta = 7.86;
constexpr double kPi = 3.14159265358979323846;

double besselI0(double x) {
    double term = 1, sum = 1;
    for (int k = 1; term > sum * 1e-12; ++k) {
        term *= (x / (2 * k)) * (x / (2 * k));
        sum += term;
    }
    return sum;
}

/// 整数倍换算的低通滤波器，算法同安卓的 ResampleKernel：左右对称，前后没有延迟
std::vector<float> makeKernel(int factor) {
    const int reach = kReach * factor;
    std::vector<double> raw(static_cast<size_t>(reach + 1));
    for (int distance = 0; distance <= reach; ++distance) {
        if (distance % factor == 0) {
            raw[static_cast<size_t>(distance)] = distance == 0 ? 1 : 0;
            continue;
        }
        const double angle = kPi * distance / factor, position = static_cast<double>(distance) / reach;
        raw[static_cast<size_t>(distance)] = std::sin(angle) / angle * besselI0(kKaiserBeta * std::sqrt(1 - position * position)) / besselI0(kKaiserBeta);
    }
    std::vector<double> sums(static_cast<size_t>(factor), 1.0);
    for (int phase = 1; phase < factor; ++phase) {
        double sum = 0;
        for (int step = -kReach; step < kReach; ++step) sum += raw[static_cast<size_t>(std::abs(phase + step * factor))];
        sums[static_cast<size_t>(phase)] = sum;
    }
    std::vector<float> taps(raw.size());
    for (size_t i = 0; i < raw.size(); ++i) taps[i] = static_cast<float>(raw[i] / sums[i % static_cast<size_t>(factor)]);
    return taps;
}

const std::vector<float> &kernel(int factor) {
    static const std::vector<float> two = makeKernel(2), four = makeKernel(4);
    return factor == 4 ? four : two;
}

} // namespace

int neri_vocal_reach(int ratio) { return ratio > 1 ? kReach * ratio : 0; }

void neri_vocal_decimate(int ratio, const float *source, float *target, int frames) {
    if (ratio <= 1) {
        std::memcpy(target, source, static_cast<size_t>(frames) * 2 * sizeof(float));
        return;
    }
    const auto &taps = kernel(ratio);
    const int reach = kReach * ratio;
    for (int frame = 0; frame < frames; ++frame) {
        const float *center = source + static_cast<ptrdiff_t>(reach + frame * ratio) * 2;
        float left = center[0], right = center[1];
        for (int distance = 1; distance < reach; ++distance) {
            const float tap = taps[static_cast<size_t>(distance)];
            left += tap * (center[-2 * distance] + center[2 * distance]);
            right += tap * (center[-2 * distance + 1] + center[2 * distance + 1]);
        }
        target[2 * frame] = left / static_cast<float>(ratio);
        target[2 * frame + 1] = right / static_cast<float>(ratio);
    }
}

// ---- 读人声 ----

namespace {

bool isDone(const NeriVocalTrack &track, int64_t index) {
    return __atomic_load_n(track.done + index, __ATOMIC_ACQUIRE) != 0;
}

/// 从人声第 first 帧起取 count 帧，超出整首范围的按静音
void gather(const NeriVocalTrack &track, int64_t first, int count, float *target) {
    constexpr float kScale = 1.0f / 32767.0f;
    const int fade = track.window - track.hop;
    int filled = 0;
    while (filled < count) {
        const int64_t at = first + filled;
        const int64_t index = at < 0 ? 0 : std::min<int64_t>(at / track.hop, track.count - 1);
        const int64_t offset = at - index * track.hop;
        if (at < 0 || offset >= track.window) {
            const int skip = at < 0 ? static_cast<int>(std::min<int64_t>(count - filled, -at)) : count - filled;
            std::fill_n(target + 2 * filled, 2 * skip, 0.0f);
            filled += skip;
            continue;
        }
        const int16_t *here = track.samples + (index * track.window + offset) * 2;
        // 重叠的开头和前一个窗口淡化；前一个没算过（刚跳到这里）就直接用这一个
        const bool fades = offset < fade && index > 0 && isDone(track, index - 1);
        const int64_t end = offset < fade ? fade : index == track.count - 1 ? track.window : track.hop;
        const int run = static_cast<int>(std::min<int64_t>(count - filled, end - offset));
        float *out = target + 2 * filled;
        if (fades) {
            const int16_t *before = track.samples + ((index - 1) * track.window + offset + track.hop) * 2;
            for (int i = 0; i < run; ++i) {
                const float rising = static_cast<float>(offset + i + 1) / static_cast<float>(fade + 1);
                out[2 * i] = (static_cast<float>(here[2 * i]) * rising + static_cast<float>(before[2 * i]) * (1 - rising)) * kScale;
                out[2 * i + 1] = (static_cast<float>(here[2 * i + 1]) * rising + static_cast<float>(before[2 * i + 1]) * (1 - rising)) * kScale;
            }
        } else {
            for (int i = 0; i < 2 * run; ++i) out[i] = static_cast<float>(here[i]) * kScale;
        }
        filled += run;
    }
}

float softClip(float value) {
    constexpr float kKnee = 0.9f;
    const float magnitude = std::fabs(value);
    if (magnitude <= kKnee) return value;
    const float over = (magnitude - kKnee) / (1 - kKnee);
    const float shaped = std::isfinite(over) ? kKnee + (1 - kKnee) * (over / (1 + over)) : 1.0f;
    return std::copysign(shaped, value);
}

} // namespace

bool neri_vocal_track_covers(const NeriVocalTrack *track, int64_t frame, int64_t frames) {
    if (track->samples == nullptr || track->done == nullptr || track->count <= 0) return false;
    const auto index = [&](int64_t at) { return std::clamp<int64_t>(at / track->ratio / track->hop, 0, track->count - 1); };
    // 换算采样率时两边各多用几个点
    const int64_t margin = neri_vocal_reach(track->ratio);
    for (int64_t i = index(std::max<int64_t>(0, frame - margin)), last = index(frame + frames + margin); i <= last; ++i)
        if (!isDone(*track, i)) return false;
    return true;
}

void neri_vocal_track_mark(uint8_t *done, int index) { __atomic_store_n(done + index, static_cast<uint8_t>(1), __ATOMIC_RELEASE); }

// ---- 混音 ----

struct NeriVocalMixer {
    double sampleRate = 48000;
    int maxFrames = 0;
    float vocal = 1, accompaniment = 1;
    std::vector<float> model, vocals;

    void interpolate(const NeriVocalTrack &track, int64_t frame, int frames) {
        if (track.ratio <= 1) return gather(track, frame, frames, vocals.data());
        const int ratio = track.ratio;
        const auto &taps = kernel(ratio);
        const int64_t base = frame / ratio;
        const int phase0 = static_cast<int>(frame % ratio);
        gather(track, base - kReach + 1, (phase0 + frames - 1) / ratio + 2 * kReach, model.data());
        for (int i = 0; i < frames; ++i) {
            const int point = phase0 + i, phase = point % ratio;
            const float *center = model.data() + 2 * (point / ratio + kReach - 1);
            float left = center[0], right = center[1];
            if (phase != 0) {
                left = right = 0;
                for (int step = 0; step < kReach; ++step) {
                    const float before = taps[static_cast<size_t>(step * ratio + phase)], after = taps[static_cast<size_t>((step + 1) * ratio - phase)];
                    left += before * center[-2 * step] + after * center[2 * (step + 1)];
                    right += before * center[-2 * step + 1] + after * center[2 * (step + 1) + 1];
                }
            }
            vocals[static_cast<size_t>(2 * i)] = left;
            vocals[static_cast<size_t>(2 * i + 1)] = right;
        }
    }
};

NeriVocalMixer *neri_vocal_mixer_create(void) { return new NeriVocalMixer(); }
void neri_vocal_mixer_destroy(NeriVocalMixer *mixer) { delete mixer; }

void neri_vocal_mixer_prepare(NeriVocalMixer *mixer, double sampleRate, int maxFrames, NeriVocalGains gains) {
    mixer->sampleRate = sampleRate;
    mixer->maxFrames = std::max(maxFrames, 512);
    mixer->vocals.assign(static_cast<size_t>(mixer->maxFrames) * 2, 0.0f);
    mixer->model.assign((static_cast<size_t>(mixer->maxFrames) + 2 * kReach + 2) * 2, 0.0f);
    // 新歌直接从目标响度开始，不先放一小段原声
    mixer->vocal = gains.enabled ? gains.vocal : 1;
    mixer->accompaniment = gains.enabled ? gains.accompaniment : 1;
}

bool neri_vocal_mixer_process(
    NeriVocalMixer *mixer, const NeriVocalTrack *track, int64_t frame, NeriVocalGains gains,
    float *const *channels, int channelCount, int stride, int frames
) {
    if (frames <= 0 || frames > mixer->maxFrames || channelCount <= 0) return false;
    float vocal = gains.enabled ? gains.vocal : 1, accompaniment = gains.enabled ? gains.accompaniment : 1;
    // 多看一小段：快用完时先把两路并到一起，不会突然断开
    const bool covered = frame >= 0 && neri_vocal_track_covers(track, frame, frames);
    const bool lasting = covered && neri_vocal_track_covers(track, frame, frames + static_cast<int64_t>(0.25 * mixer->sampleRate));
    if (!lasting && vocal != accompaniment) vocal = accompaniment = std::max(vocal, accompaniment);
    if (!covered && mixer->vocal != mixer->accompaniment) mixer->vocal = mixer->accompaniment = std::max(mixer->vocal, mixer->accompaniment);

    const float limit = static_cast<float>(frames / (0.12 * mixer->sampleRate));
    const float fromVocal = mixer->vocal, fromAccompaniment = mixer->accompaniment;
    const float toVocal = fromVocal + std::clamp(vocal - fromVocal, -limit, limit);
    const float toAccompaniment = fromAccompaniment + std::clamp(accompaniment - fromAccompaniment, -limit, limit);
    mixer->vocal = toVocal;
    mixer->accompaniment = toAccompaniment;
    if (fromVocal == 1 && fromAccompaniment == 1 && toVocal == 1 && toAccompaniment == 1) return false;

    const bool separate = covered && (fromVocal != fromAccompaniment || toVocal != toAccompaniment);
    if (separate) mixer->interpolate(*track, frame, frames);
    const float vocalStep = (toVocal - fromVocal) / static_cast<float>(frames), accompanimentStep = (toAccompaniment - fromAccompaniment) / static_cast<float>(frames);
    const float *vocals = mixer->vocals.data();
    const bool clips = std::max({fromVocal, fromAccompaniment, toVocal, toAccompaniment}) > 1 || separate;
    // 输出 = 伴奏响度 × 原曲 +（人声响度 − 伴奏响度）× 人声
    for (int channel = 0; channel < std::min(channelCount, 2); ++channel) {
        float *samples = channels[channel];
        for (int i = 0; i < frames; ++i) {
            const float music = fromAccompaniment + accompanimentStep * static_cast<float>(i + 1);
            float value = samples[i * stride] * music;
            if (separate) {
                const float difference = fromVocal + vocalStep * static_cast<float>(i + 1) - music;
                value += difference * (channelCount == 1 ? 0.5f * (vocals[2 * i] + vocals[2 * i + 1]) : vocals[2 * i + channel]);
            }
            samples[i * stride] = clips ? softClip(value) : value;
        }
    }
    return separate;
}
