#include "NeriSound.h"

#include "Leveller.h"
#include "NeriChainEngine.h"
#include "PitchShifter.h"
#include "dsp/neri_dsp_engine.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <memory>
#include <vector>

// 引擎按自己的个数读参数，这边的数组短了就会读到外面去
static_assert(NeriSoundParamCount == neri::dsp::kParamCount, "NeriSoundParamCount has to match the shared engine");

namespace {

constexpr float kHalfPower = 0.70710678f;

void run(neri::dsp::Engine &engine, float *block, int frames, neri::dsp::LinkedGains *link = nullptr) {
    auto *bytes = reinterpret_cast<uint8_t *>(block);
    engine.process(bytes, bytes, static_cast<size_t>(frames) * 2 * sizeof(float), link);
}

/// 中置和环绕各用一份引擎，参数和左右两个声道一样。`whole` 照常处理铺开以前的声音，
/// 压缩器、限幅器压低多少由它说了算，这样六个声道合起来就是原来的音效
struct Surround {
    neri::dsp::Engine whole, center, rear;
    neri::dsp::LinkedGains gains;
    std::vector<float> wholeBlock, centerBlock, rearBlock;

    void prepare(int rate, int frames) {
        for (auto *block : {&wholeBlock, &centerBlock, &rearBlock}) block->assign(static_cast<size_t>(frames) * 2, 0.0f);
        for (auto *engine : {&whole, &center, &rear}) engine->configure(rate, 2, neri::dsp::kEncodingPcmFloat);
        gains.reserve(frames);
    }

    /// `front` 是左右两个声道，和 `centerBlock`、`rearBlock` 一样都已经铺开
    void process(neri::dsp::Engine &frontEngine, float *front, int frames) {
        gains.begin(true);
        run(whole, wholeBlock.data(), frames, &gains);
        gains.begin(false);
        run(frontEngine, front, frames, &gains);
        run(rear, rearBlock.data(), frames, &gains);
        run(center, centerBlock.data(), frames, &gains);
        // 混响、声场这些会让中置的左右两边不一样，不一样的那部分中置放不出来，还给左右两个声道
        for (int i = 0; i < frames; ++i) {
            float *pair = centerBlock.data() + 2 * i;
            const float middle = 0.5f * (pair[0] + pair[1]), side = kHalfPower * 0.5f * (pair[0] - pair[1]);
            pair[0] = middle;
            front[2 * i] += side;
            front[2 * i + 1] -= side;
        }
    }
};

} // namespace

struct NeriSound {
    neri::dsp::Engine engine;
    std::unique_ptr<Surround> surround;
    NeriChain chain;
    neri::ios::Leveller leveller;
    std::unique_ptr<neri::ios::PitchShifter> pitch;
    std::vector<float> interleaved, left, right, spare;
    double sampleRate = 48000;
    int maxFrames = 0;
    bool usesEffects = false, levels = false;
    float balance = 0, wantedBalance = 0;

    template <typename Work> void each(Work work) {
        work(engine);
        if (!surround) return;
        work(surround->whole);
        work(surround->center);
        work(surround->rear);
    }

    /// `spread` 不为空时环绕和中置跟着一起偏
    void balanced(float *samples, int frames, Surround *spread) {
        // 大约五分之一秒走完全程，拖动时听不到咔哒声
        const float step = 5.0f / static_cast<float>(sampleRate);
        for (int i = 0; i < frames; ++i) {
            balance += std::clamp(wantedBalance - balance, -step, step);
            const float toLeft = std::min(1.0f, 1 - balance), toRight = std::min(1.0f, 1 + balance);
            samples[2 * i] *= toLeft;
            samples[2 * i + 1] *= toRight;
            if (!spread) continue;
            spread->rearBlock[static_cast<size_t>(2 * i)] *= toLeft;
            spread->rearBlock[static_cast<size_t>(2 * i + 1)] *= toRight;
            // 中间的声音跟着偏过去：少掉的那份只留在一边，两只耳朵听到的和双声道时一样
            float &center = spread->centerBlock[static_cast<size_t>(2 * i)];
            const float both = std::min(toLeft, toRight);
            samples[2 * i] += center * kHalfPower * (toLeft - both);
            samples[2 * i + 1] += center * kHalfPower * (toRight - both);
            center *= both;
        }
    }

    /// 音量均衡以后、音效以前铺开。前两个声道来回都在 `interleaved` 里
    void spread(NeriSpatialStage *stage, int64_t frame, bool allowed, int frames) {
        float *front = interleaved.data();
        std::copy_n(front, static_cast<size_t>(frames) * 2, surround->wholeBlock.data());
        std::array<float *, NeriSpatialChannels> to{front, front + 1, spare.data(), spare.data() + 1, surround->rearBlock.data(), surround->rearBlock.data() + 1};
        neri_spatial_stage_play(stage, frame, allowed, levels ? leveller.gains() : nullptr, to.data(), 2, frames);
        for (int i = 0; i < frames; ++i) {
            // 中置当作两边一样的声音，混响、人声清晰度这些才和原来一样
            surround->centerBlock[static_cast<size_t>(2 * i)] = surround->centerBlock[static_cast<size_t>(2 * i + 1)] = spare[static_cast<size_t>(2 * i)];
        }
    }

    void process(float *const *channels, int count, int stride, int frames, NeriSpatialStage *stage, int64_t frame, bool allowed);
};

NeriSound *neri_sound_create(bool shiftsPitch, bool spreads) {
    auto *sound = new NeriSound();
    if (spreads) sound->surround = std::make_unique<Surround>();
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
    const int rate = static_cast<int>(std::lround(sampleRate));
    sound->engine.configure(rate, 2, neri::dsp::kEncodingPcmFloat);
    if (Surround *surround = sound->surround.get()) {
        sound->spare.assign(frames * 2, 0.0f);
        surround->prepare(rate, sound->maxFrames);
    }
    sound->leveller.prepare(sampleRate, sound->maxFrames, prior);
    if (sound->pitch && !sound->pitch->prepare(sampleRate, sound->maxFrames)) sound->pitch.reset();
}

void neri_sound_update(NeriSound *sound, NeriSoundControls controls, bool immediately) {
    sound->usesEffects = controls.usesEffects;
    sound->levels = controls.levels;
    sound->leveller.tune(controls.sourceGain, controls.maxGain);
    sound->wantedBalance = std::clamp(controls.balance, -1.0f, 1.0f);
    sound->each([&](neri::dsp::Engine &engine) { engine.setParams(controls.params, neri::dsp::kParamCount); });
    if (sound->pitch) sound->pitch->setSemitones(controls.semitones);
    if (immediately) {
        sound->balance = sound->wantedBalance;
        sound->leveller.settle();
        if (controls.usesEffects) sound->each([](neri::dsp::Engine &engine) { engine.reset(); });
    }
}

void neri_sound_reset(NeriSound *sound) {
    sound->each([](neri::dsp::Engine &engine) { engine.reset(); });
    sound->chain.reset();
    if (sound->pitch) sound->pitch->reset();
}

void NeriSound::process(float *const *channels, int count, int stride, int frames, NeriSpatialStage *stage, int64_t frame, bool allowed) {
    for (int start = 0; start < frames; start += maxFrames) {
        const int length = std::min(maxFrames, frames - start);
        const float *sourceLeft = channels[0] + start * stride;
        const float *sourceRight = channels[count - 1] + start * stride;
        float *block = interleaved.data();
        if (pitch) {
            float *pitchLeft = left.data(), *pitchRight = right.data();
            for (int i = 0; i < length; ++i) {
                pitchLeft[i] = sourceLeft[i * stride];
                pitchRight[i] = sourceRight[i * stride];
            }
            pitch->process(pitchLeft, pitchRight, length);
            for (int i = 0; i < length; ++i) {
                block[2 * i] = pitchLeft[i];
                block[2 * i + 1] = pitchRight[i];
            }
        } else {
            for (int i = 0; i < length; ++i) {
                block[2 * i] = sourceLeft[i * stride];
                block[2 * i + 1] = sourceRight[i * stride];
            }
        }
        // 和安卓一样，模组的在应用自己的音效之前
        chain.process(block, length);
        if (levels) leveller.process(block, length);
        if (stage) spread(stage, frame + start, allowed, length);
        if (usesEffects || !engine.idle()) {
            if (stage) surround->process(engine, block, length);
            else run(engine, block, length);
        }
        if (balance != 0 || wantedBalance != 0) balanced(block, length, stage ? surround.get() : nullptr);
        for (int i = 0; i < length; ++i) {
            if (count == 1) {
                channels[0][(start + i) * stride] = 0.5f * (block[2 * i] + block[2 * i + 1]);
            } else {
                channels[0][(start + i) * stride] = block[2 * i];
                channels[1][(start + i) * stride] = block[2 * i + 1];
            }
        }
        if (!stage) continue;
        for (int i = 0; i < length; ++i) {
            const int at = (start + i) * stride;
            const auto from = static_cast<size_t>(2 * i);
            channels[2][at] = surround->centerBlock[from];
            channels[3][at] = spare[from + 1];
            channels[4][at] = surround->rearBlock[from];
            channels[5][at] = surround->rearBlock[from + 1];
        }
    }
}

void neri_sound_process(NeriSound *sound, float *const *channels, int count, int stride, int frames) {
    // 多声道的歌很少，音效引擎只认双声道，原样放过去
    if (count < 1 || count > 2 || sound->maxFrames == 0) {
        sound->chain.refuse();
        return;
    }
    sound->process(channels, count, stride, frames, nullptr, 0, false);
}

void neri_sound_spread(NeriSound *sound, NeriSpatialStage *stage, int64_t frame, bool allowed, float *const *channels, int stride, int frames) {
    if (!sound->surround || sound->maxFrames == 0) return;
    sound->process(channels, 2, stride, frames, stage, frame, allowed);
}

NeriChain *neri_sound_chain(NeriSound *sound) { return &sound->chain; }

NeriLoudness neri_sound_loudness(const NeriSound *sound) { return sound->leveller.measured(); }

NeriSoundMeter neri_sound_take_meter(NeriSound *sound) {
    const auto stats = sound->engine.takeStats();
    const double played = static_cast<double>(stats.processedFrames) / sound->sampleRate;
    return {stats.maxLimiterReductionDb, played > 0 ? static_cast<float>(static_cast<double>(stats.processingNanos) / 1e9 / played) : 0};
}
