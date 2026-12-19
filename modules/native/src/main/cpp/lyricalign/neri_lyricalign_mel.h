#pragma once

#include "lyricalign/neri_lyricalign_resampler.h"
#include "vocalsep/neri_vocalsep_fft.h"

#include <array>
#include <cstdint>
#include <vector>

namespace neri::lyricalign {

constexpr int kMelBands = 80;
constexpr int kMelFramesPerSecond = 100;
/** 模型每次看 20 秒，两边各 2 秒只当上下文，中间 16 秒的结果才留下 */
constexpr int kWindowMelFrames = 20 * kMelFramesPerSecond;
constexpr int kContextMelFrames = 2 * kMelFramesPerSecond;
constexpr int kCoreMelFrames = kWindowMelFrames - 2 * kContextMelFrames;

/**
 * 边收音频边算梅尔谱，收完后按窗口取出模型的输入
 *
 * 只保存每帧 80 个频带的对数能量，不保存波形。响度要按整首歌归一化，收完才知道；
 * 波形乘一个系数，对数能量就是加一个数，所以留到取窗口时再加
 */
class MelRecorder {
public:
    explicit MelRecorder(int sourceRate);

    bool valid() const { return resampler_.valid(); }

    void push(const float* mono, int count);
    void finish();

    /** 16 kHz 下的样本数，收完后才准确 */
    int64_t samples() const { return samples_; }
    int windowCount() const;

    /** 写出 kMelBands * kWindowMelFrames 个数，按 [频带][帧] 排列；歌曲范围以外当作静音 */
    void window(int index, float* out) const;

    /** 释放只有第 index 个窗口以前才用得到的内容 */
    void releaseBefore(int index);

private:
    static constexpr int kFftSize = 512;
    static constexpr int kHop = kSampleRate / kMelFramesPerSecond;
    static constexpr int kWindow = 400;
    static constexpr int kBlockFrames = 1024;

    struct Band {
        int firstBin = 0;
        int firstWeight = 0;
        int count = 0;
    };

    void absorb(const float* resampled, size_t count);
    void analyzeFrame(const float* samples);
    const uint16_t* frame(int64_t index) const;

    Resampler resampler_;
    vocalsep::RealFft fft_;
    std::array<float, kWindow> hann_{};
    std::array<Band, kMelBands> bands_{};
    std::vector<float> weights_;
    std::vector<float> resampled_;
    std::vector<float> pending_;
    /** 一块装 kBlockFrames 帧；释放了的是空的 */
    std::vector<std::vector<uint16_t>> blocks_;
    int64_t frames_ = 0;
    int64_t samples_ = 0;
    double energy_ = 0.0;
};

} // namespace neri::lyricalign
