#pragma once

#include "lyricalign/neri_lyricalign_mel.h"
#include "lyricalign/neri_lyricalign_song.h"

#include <algorithm>
#include <memory>
#include <vector>

namespace neri::lyricalign {

/** 模型每 20 毫秒输出一帧，一个窗口是 20 秒 */
constexpr int kWindowScoreFrames = 20 * kScoreFramesPerSecond;
constexpr int kContextScoreFrames = 2 * kScoreFramesPerSecond;
constexpr int kCoreScoreFrames = kWindowScoreFrames - 2 * kContextScoreFrames;

/**
 * 一首歌从音频到逐帧读音概率的全过程，同一时刻只能有一个线程使用
 *
 * 先按顺序送完音频，再逐个窗口取输入、交回模型输出；要两个模型互相核对时，一个听完整首再换下一个。
 * 用过的音频随时释放，最后只留下概率；同一首歌换了歌词，可以直接再对齐一次
 */
class SongSession {
public:
    explicit SongSession(int sourceRate);

    bool valid() const { return recorder_ != nullptr && recorder_->valid(); }

    void push(const float* mono, int count);

    /** 音频送完，返回每个模型要跑几个窗口；listeners 是一共有几个模型来听，至少一个 */
    int finishAudio(int listeners);

    /** 写出 kMelBands * kWindowMelFrames 个数；最后一个模型交回输出的窗口不能再取 */
    bool readWindow(int index, float* out) const;

    /**
     * 收下第 listener 个模型对一个窗口的输出，必须从 0 开始按顺序交
     * values 是 kWindowScoreFrames 帧，每帧 symbols 个符号的得分；voiced 时后面还有一个数，是有没有人唱
     */
    bool storeScores(int listener, int index, const float* values, int symbols, bool voiced);

    /** 每个模型都听完了所有窗口 */
    bool ready() const { return windows_ > 0 && stored_ == windows_ * listeners(); }

    int listeners() const { return static_cast<int>(heard_.size()); }

    FrameScores scores(int listener) const;

private:
    struct Heard {
        std::vector<uint16_t> scores;
        std::vector<float> voicing;
    };

    /** 最后一个模型已经听完几个窗口，它们的音频没人再用 */
    int finishedWindows() const { return std::max(stored_ - windows_ * (listeners() - 1), 0); }

    std::unique_ptr<MelRecorder> recorder_;
    std::vector<Heard> heard_;
    int symbols_ = 0;
    int windows_ = 0;
    /** 所有模型加起来 */
    int stored_ = 0;
    int frames_ = 0;
};

} // namespace neri::lyricalign
