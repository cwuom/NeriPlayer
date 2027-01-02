#include "NeriSound.h"

#include "Leveller.h"
#include "NeriChainEngine.h"
#include "PitchShifter.h"
#include "dsp/neri_dsp_engine.h"

#include <algorithm>
#include <cmath>
#include <memory>
#include <vector>

// 引擎按自己的个数读参数，这边的数组短了就会读到外面去
static_assert(NeriSoundParamCount == neri::dsp::kParamCount, "NeriSoundParamCount has to match the shared engine");

struct NeriSound {
    neri::dsp::Engine engine;
    NeriChain chain;
    neri::ios::Leveller leveller;
    std::unique_ptr<neri::ios::PitchShifter> pitch;
    std::vector<float> interleaved, left, right;
    double sampleRate = 48000;
    int maxFrames = 0;
    bool usesEffects = false, levels = false;
    float balance = 0, wantedBalance = 0;

    void balanced(float *samples, int frames) {
        // 大约五分之一秒走完全程，拖动时听不到咔哒声
        const float step = 5.0f / static_cast<float>(sampleRate);
        for (int i = 0; i < frames; ++i) {
            balance += std::clamp(wantedBalance - balance, -step, step);
            samples[2 * i] *= std::min(1.0f, 1 - balance);
            samples[2 * i + 1] *= std::min(1.0f, 1 + balance);
        }
    }
};

NeriSound *neri_sound_create(bool shiftsPitch) {
    auto *sound = new NeriSound();
    if (shiftsPitch) sound->pitch = std::make_unique<neri::ios::PitchShifter>();
    return sound;
}

void neri_sound_destroy(NeriSound *sound) { delete sound; }

void neri_sound_prepare(NeriSound *sound, double sampleRate, int maxFrames, NeriLoudness prior) {
    sound->sampleRate = sampleRate;
    sound->maxFrames = std::max(maxFrames, 512);
    const auto frames = static_cast<size_t>(sound->maxFrames);
    sound->interleaved.assign(frames * 2, 0.0f);
    sound->left.assign(frames, 0.0f);
    sound->right.assign(frames, 0.0f);
    // 单声道也按双声道处理，结果再合回去，立体声类效果才有意义
    sound->engine.configure(static_cast<int>(std::lround(sampleRate)), 2, neri::dsp::kEncodingPcmFloat);
    sound->leveller.prepare(sampleRate, sound->maxFrames, prior);
    if (sound->pitch && !sound->pitch->prepare(sampleRate, sound->maxFrames)) sound->pitch.reset();
}

void neri_sound_update(NeriSound *sound, NeriSoundControls controls, bool immediately) {
    sound->usesEffects = controls.usesEffects;
    sound->levels = controls.levels;
    sound->leveller.tune(controls.sourceGain, controls.maxGain);
    sound->wantedBalance = std::clamp(controls.balance, -1.0f, 1.0f);
    sound->engine.setParams(controls.params, neri::dsp::kParamCount);
    if (sound->pitch) sound->pitch->setSemitones(controls.semitones);
    if (immediately) {
        sound->balance = sound->wantedBalance;
        sound->leveller.settle();
        if (controls.usesEffects) sound->engine.reset();
    }
}

void neri_sound_reset(NeriSound *sound) {
    sound->engine.reset();
    sound->chain.reset();
    if (sound->pitch) sound->pitch->reset();
}

namespace {

/// 应用自己的音效，在模组和音量均衡以后
void shape(NeriSound *sound, float *block, int length) {
    if (sound->usesEffects || !sound->engine.idle()) {
        auto *bytes = reinterpret_cast<uint8_t *>(block);
        sound->engine.process(bytes, bytes, static_cast<size_t>(length) * 2 * sizeof(float));
    }
    if (sound->balance != 0 || sound->wantedBalance != 0) sound->balanced(block, length);
}

/// `stage` 不为空时在音量均衡以后、音效以前铺开
void process(NeriSound *sound, float *const *channels, int count, int stride, int frames, NeriSpatialStage *stage, int64_t frame, bool allowed) {
    for (int start = 0; start < frames; start += sound->maxFrames) {
        const int length = std::min(sound->maxFrames, frames - start);
        const float *sourceLeft = channels[0] + start * stride;
        const float *sourceRight = channels[count - 1] + start * stride;
        float *block = sound->interleaved.data();
        if (sound->pitch) {
            float *left = sound->left.data(), *right = sound->right.data();
            for (int i = 0; i < length; ++i) {
                left[i] = sourceLeft[i * stride];
                right[i] = sourceRight[i * stride];
            }
            sound->pitch->process(left, right, length);
            for (int i = 0; i < length; ++i) {
                block[2 * i] = left[i];
                block[2 * i + 1] = right[i];
            }
        } else {
            for (int i = 0; i < length; ++i) {
                block[2 * i] = sourceLeft[i * stride];
                block[2 * i + 1] = sourceRight[i * stride];
            }
        }
        // 和安卓一样，模组的在应用自己的音效之前
        sound->chain.process(block, length);
        if (sound->levels) sound->leveller.process(block, length);
        if (stage) neri_spatial_stage_play(stage, frame + start, allowed, sound->levels ? sound->leveller.gains() : nullptr, block, length);
        shape(sound, block, length);
        for (int i = 0; i < length; ++i) {
            if (count == 1) {
                channels[0][(start + i) * stride] = 0.5f * (block[2 * i] + block[2 * i + 1]);
            } else {
                channels[0][(start + i) * stride] = block[2 * i];
                channels[1][(start + i) * stride] = block[2 * i + 1];
            }
        }
    }
}

} // namespace

void neri_sound_process(NeriSound *sound, float *const *channels, int count, int stride, int frames) {
    // 多声道的歌很少，音效引擎只认双声道，原样放过去
    if (count < 1 || count > 2 || sound->maxFrames == 0) {
        sound->chain.refuse();
        return;
    }
    process(sound, channels, count, stride, frames, nullptr, 0, false);
}

void neri_sound_spread(NeriSound *sound, NeriSpatialStage *stage, int64_t frame, bool allowed, float *const *channels, int stride, int frames) {
    if (sound->maxFrames > 0) process(sound, channels, 2, stride, frames, stage, frame, allowed);
}

void neri_sound_surround(NeriSound *sound, NeriSpatialBed *bed, int64_t frame, float *const *channels, int stride, int frames) {
    float *const block = sound->interleaved.data();
    const int most = std::min(sound->maxFrames, static_cast<int>(NeriSpatialBedLongest));
    for (int start = 0; start < frames && most > 0; start += most) {
        const int length = std::min(most, frames - start);
        float *part[NeriSpatialChannels];
        for (int channel = 0; channel < NeriSpatialChannels; ++channel) part[channel] = channels[channel] + start * stride;
        // 换了地方，上一处的尾音不能带过来
        if (neri_spatial_bed_take(bed, frame + start, part, stride, length)) neri_sound_reset(sound);
        while (const int count = neri_spatial_bed_next(bed, block, sound->maxFrames)) {
            if (sound->levels) sound->leveller.process(block, count);
            shape(sound, block, count);
            neri_spatial_bed_push(bed, block, count);
        }
        neri_spatial_bed_give(bed, frame + start, part, stride, length);
    }
}

NeriChain *neri_sound_chain(NeriSound *sound) { return &sound->chain; }

NeriLoudness neri_sound_loudness(const NeriSound *sound) { return sound->leveller.measured(); }

NeriSoundMeter neri_sound_take_meter(NeriSound *sound) {
    const auto stats = sound->engine.takeStats();
    const double played = static_cast<double>(stats.processedFrames) / sound->sampleRate;
    return {stats.maxLimiterReductionDb, played > 0 ? static_cast<float>(static_cast<double>(stats.processingNanos) / 1e9 / played) : 0};
}
