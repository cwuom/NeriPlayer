#pragma once

#include "dsp/neri_dsp_chain_nodes.h"
#include "dsp/neri_dsp_pcm.h"

#include <array>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>

namespace neri::dsp {

// 每个环节在数组里的样子：种类、是否启用、干湿比，后面是它自己的参数
constexpr int kChainNodeStride = 3 + kChainNodeParams;
constexpr int kChainMaxNodes = 32;
constexpr size_t kChainMaxBytes = 16u * 1024u * 1024u;

/**
 * 最后一道把关：效果叠得再多，也不会比原来的音乐响出一大截，更不会超过满幅
 *
 * 参照的是原来的声音最近有多响，它安静下来以后参照值慢慢降，混响和回声的尾巴不受影响
 */
class LoudnessGuard {
public:
    void configure(double sampleRate);
    void reset();
    void listen(const ChainBlock& input);
    void apply(const ChainBlock& output);

private:
    double sampleRate_ = 48000.0;
    float reference_ = 0.0f;
    float level_ = 0.0f;
    float gain_ = 1.0f;
    PeakLimiter limiter_;

    friend class ChainProgram;
};

/** 一条建好的效果链。在后台建，交给播放线程使用，用完再交回后台释放 */
class ChainProgram {
public:
    // 种类不认识、环节太多或太占内存时返回空；内存不够时抛出 bad_alloc
    static std::unique_ptr<ChainProgram> build(const float* layout, int nodeCount, int sampleRate, int channels);

    bool fits(int sampleRate, int channels) const {
        return sampleRate == sampleRate_ && channels == channels_;
    }

    // 环节的种类和顺序没变时才能只改参数，返回假表示要重新建
    bool setParams(const float* layout, int nodeCount);
    void reset();
    void process(const ChainBlock& block);

    // 参数正在变的时候算得细一些，平时一次多算几个样本更省电
    int blockFrames() const {
        return moving_ > 0 ? kMovingBlockFrames : kChainBlockFrames;
    }

    float takeMinGain() {
        return guard_.limiter_.takeMinGain();
    }

private:
    struct Slot {
        ChainNodeKind kind;
        std::unique_ptr<ChainNode> node;
        Glide mix;
        bool resting = false;
        int woken = 0;
    };

    ChainProgram(int sampleRate, int channels);
    static void apply(Slot& slot, const float* entry, bool snap);
    void run(Slot& slot, const ChainBlock& block);

    static constexpr int kMovingBlockFrames = 32;

    const int sampleRate_;
    const int channels_;
    const int wakeFrames_;
    int moving_ = 0;
    std::vector<Slot> slots_;
    LoudnessGuard guard_;
    std::array<std::array<float, kChainBlockFrames>, kChainMaxChannels> dry_{};
};

struct ChainStats {
    int64_t processedFrames = 0;
    int64_t cpuNanos = 0;
    float limiterReductionDb = 0.0f;
    int64_t recoveries = 0;
};

/**
 * 播放线程独占。换链时新旧两条一起算一小会儿，声音平滑过去；没有链时逐字节原样通过
 *
 * 输出与输入等长、没有延迟，所以播放进度、歌词和画面都不用跟着调整
 */
class ChainEngine {
public:
    static constexpr int kStatusIdle = 1;
    static constexpr int kStatusProcessed = 2;
    static constexpr int kStatusRecovered = 4;
    static constexpr int kStatusFading = 8;
    static constexpr int kStatusRetired = 16;

    // 采样率或声道变了，装着的链不再适用，会被一起放掉
    bool configure(int sampleRate, int channels, int encoding);
    bool configured() const {
        return sampleRate_ > 0;
    }
    int frameBytes() const {
        return channels_ * bytesPerSample_;
    }

    // 空表示退回原来的声音。smooth 为假时立刻生效，用在还没有出声的时候。上一次还没过渡完或格式不合时拒绝
    bool install(std::unique_ptr<ChainProgram>& next, bool smooth);
    // 过渡完的旧链，由调用方拿去别的线程释放
    std::unique_ptr<ChainProgram> takeRetired();
    bool setParams(const float* layout, int nodeCount);
    void reset();
    int process(const uint8_t* input, uint8_t* output, size_t bytes);
    ChainStats takeStats();

private:
    using Planes = std::array<std::array<float, kChainBlockFrames>, kChainMaxChannels>;

    bool idle() const {
        return current_ == nullptr && previous_ == nullptr && !fading_;
    }
    bool renderBlock(const uint8_t* input, uint8_t* output, int frames);
    int blockFrames(size_t available) const;
    bool runProgram(ChainProgram* program, Planes& planes, int frames);
    void crossfade(int frames);
    void encode(uint8_t* output, int frames);
    void finishFade();

    int sampleRate_ = 0;
    int channels_ = 0;
    int encoding_ = 0;
    int bytesPerSample_ = 0;
    int fadeFrames_ = 1;
    int wakeFrames_ = 1;
    int faded_ = 0;
    bool fading_ = false;
    std::unique_ptr<ChainProgram> current_;
    std::unique_ptr<ChainProgram> previous_;
    std::unique_ptr<ChainProgram> retired_;
    Planes dry_{};
    Planes wet_{};
    Planes old_{};
    TriangularDither dither_;
    ChainStats stats_;
};

} // namespace neri::dsp
