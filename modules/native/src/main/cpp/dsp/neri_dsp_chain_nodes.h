#pragma once

#include "dsp/neri_dsp_primitives.h"

#include <array>
#include <cstddef>
#include <memory>

namespace neri::dsp {

constexpr int kChainMaxChannels = 8;
constexpr int kChainBlockFrames = 128;
constexpr int kChainNodeParams = 6;

// 顺序与 Kotlin 的 AudioNodeKind 一致，只能往后加
enum class ChainNodeKind : int {
    Gain = 0,
    Peak,
    LowShelf,
    HighShelf,
    LowPass,
    HighPass,
    BandPass,
    Notch,
    Delay,
    Chorus,
    Reverb,
    Compressor,
    Limiter,
    Saturation,
    Tremolo,
    Width,
    Balance,
    Pan,
    Channels,
    Crossfeed,
    Count,
};

struct ChainFormat {
    double sampleRate;
    int channels;
};

// 一小段平面排列的声音。smoothing 是参数在这一段里向目标靠近的比例
struct ChainBlock {
    std::array<float*, kChainMaxChannels> data;
    int channels;
    int frames;
    float smoothing;
};

// 起步和收尾都没有折角的过渡曲线，t 从 0 到 1
inline float easeInOut(float t) {
    return t * t * (3.0f - 2.0f * t);
}

/**
 * 参数的平滑值：每段开头定好起点和终点，段内走直线
 *
 * 前后追两次，开始动和停下来的那一刻都不会有折角，纯音里也听不见咔嗒声
 */
class Glide {
public:
    void set(float target, bool snap) {
        target_ = target;
        if (snap) {
            lead_ = target;
            value_ = target;
        }
    }

    ParameterRamp ramp(const ChainBlock& block) {
        const float start = value_;
        if (!settled()) {
            lead_ += (target_ - lead_) * block.smoothing;
            value_ += (lead_ - value_) * block.smoothing;
            const float near = 2.0e-5f * std::max(1.0f, std::fabs(target_));
            if (std::fabs(target_ - value_) <= near && std::fabs(target_ - lead_) <= near) {
                lead_ = target_;
                value_ = target_;
            }
        }
        return ParameterRamp{start, value_, (value_ - start) / static_cast<float>(block.frames), 0};
    }

    bool settled() const {
        return value_ == target_ && lead_ == target_;
    }

    float value() const {
        return value_;
    }

private:
    float target_ = 0.0f;
    float lead_ = 0.0f;
    float value_ = 0.0f;
};

using ChainParams = std::array<float, kChainNodeParams>;

/**
 * 效果链里的一环，直接改写传入的声音
 *
 * 内存只在构造时分配；之后的每个调用都在播放线程上，不分配内存，也不加锁
 */
class ChainNode {
public:
    virtual ~ChainNode() = default;
    // 参数已经收进允许的范围。snap 为真时直接到位，否则慢慢过去
    virtual void setParams(const ChainParams& params, bool snap) = 0;
    virtual void reset() = 0;
    virtual void process(const ChainBlock& block) = 0;
};

// 把脚本给的数字收进安全范围，非有限值换成下限
void sanitizeChainParams(ChainNodeKind kind, ChainParams& params);

// 这个格式下用不上时返回空，例如单声道没有左右可言
std::unique_ptr<ChainNode> makeChainNode(ChainNodeKind kind, const ChainFormat& format);

// 需要占用的延迟线字节数，建之前先算总账
size_t chainNodeBytes(ChainNodeKind kind, const ChainFormat& format);

/** 不看以后的样本，输出立刻不超过上限，放开时先等一小会儿再慢慢回升 */
class PeakLimiter {
public:
    void configure(double sampleRate);
    // 上限慢慢移过去，移动中的每个样本也不超过当时的上限
    void setParams(float ceiling, float releaseMs, bool snap);
    void reset();
    void process(const ChainBlock& block);

    // 取走这段时间里压得最狠的一次，1 表示没有动过
    float takeMinGain();

private:
    float listen(float highest, int frames);

    double sampleRate_ = 48000.0;
    Glide ceiling_;
    float release_ = 1.0f;
    float gain_ = 1.0f;
    float minGain_ = 1.0f;
    int holdFrames_ = 0;
    int held_ = 0;
    // 上限移动时记着最近的峰值，这一段和上一段各一个
    float peak_ = 0.0f;
    float lastPeak_ = 0.0f;
    int peakFrames_ = 0;
};

} // namespace neri::dsp
