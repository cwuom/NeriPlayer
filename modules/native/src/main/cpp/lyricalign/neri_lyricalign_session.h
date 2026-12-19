#pragma once

#include "lyricalign/neri_lyricalign_mel.h"
#include "lyricalign/neri_lyricalign_song.h"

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
 * 先按顺序送完音频，再逐个窗口取输入、交回模型输出。用过的音频随时释放，
 * 最后只留下概率；同一首歌换了歌词，可以直接再对齐一次
 */
class SongSession {
public:
    explicit SongSession(int sourceRate);

    bool valid() const { return recorder_ != nullptr && recorder_->valid(); }

    void push(const float* mono, int count);

    /** 音频送完，返回一共要跑几个窗口 */
    int finishAudio();

    /** 写出 kMelBands * kWindowMelFrames 个数；已经交回输出的窗口不能再取 */
    bool readWindow(int index, float* out) const;

    /**
     * 收下一个窗口的模型输出，必须从 0 开始按顺序交
     * values 是 kWindowScoreFrames 帧，每帧 symbols 个符号的得分；voiced 时后面还有一个数，是有没有人唱
     */
    bool storeScores(int index, const float* values, int symbols, bool voiced);

    /** 已经收齐所有窗口 */
    bool ready() const { return windows_ > 0 && stored_ == windows_; }

    FrameScores scores() const;

private:
    std::unique_ptr<MelRecorder> recorder_;
    std::vector<uint16_t> scores_;
    std::vector<float> voicing_;
    int symbols_ = 0;
    int windows_ = 0;
    int stored_ = 0;
    int frames_ = 0;
};

} // namespace neri::lyricalign
