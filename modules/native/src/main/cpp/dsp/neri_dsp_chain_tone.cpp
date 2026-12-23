#include "dsp/neri_dsp_chain_parts.h"

namespace neri::dsp {
namespace {

class GainNode final : public ChainNode {
public:
    void setParams(const ChainParams& params, bool snap) override {
        gain_.set(params[0] <= -60.0f ? 0.0f : dbToGain(params[0]), snap);
    }

    void reset() override {}

    void process(const ChainBlock& block) override {
        const auto gain = gain_.ramp(block);
        for (int channel = 0; channel < block.channels; ++channel) {
            applyGainRamp(block.data[static_cast<size_t>(channel)], block.frames, gain);
        }
    }

private:
    Glide gain_;
};

class FilterNode final : public ChainNode {
public:
    FilterNode(ChainNodeKind kind, const ChainFormat& format) : kind_(kind), sampleRate_(format.sampleRate) {}

    void setParams(const ChainParams& params, bool snap) override {
        // 音高按倍频程变化才听着均匀
        octave_.set(std::log2(params[0]), snap);
        q_.set(std::log2(params[1]), snap);
        gainDb_.set(params[2], snap);
        if (snap) coefficients_ = design();
    }

    void reset() override {
        states_.fill(SvfState{});
    }

    void process(const ChainBlock& block) override {
        if (octave_.settled() && q_.settled() && gainDb_.settled()) {
            processSteady(block);
        } else {
            processMoving(block);
        }
    }

private:
    SvfCoefficients design() const {
        return designSvf(kind_, sampleRate_, std::exp2(double(octave_.value())), std::exp2(double(q_.value())), gainDb_.value());
    }

    // 两个声道放在同一个循环里，两条互不相干的递归可以一起算
    void processSteady(const ChainBlock& block) {
        const SvfCoefficients c = coefficients_;
        int channel = 0;
        for (; channel + 1 < block.channels; channel += 2) {
            const auto index = static_cast<size_t>(channel);
            float* left = block.data[index];
            float* right = block.data[index + 1];
            SvfState l = states_[index];
            SvfState r = states_[index + 1];
            for (int i = 0; i < block.frames; ++i) {
                left[i] = static_cast<float>(l.tick(c, left[i]));
                right[i] = static_cast<float>(r.tick(c, right[i]));
            }
            states_[index] = l;
            states_[index + 1] = r;
        }
        if (channel < block.channels) {
            const auto index = static_cast<size_t>(channel);
            float* data = block.data[index];
            SvfState state = states_[index];
            for (int i = 0; i < block.frames; ++i) {
                data[i] = static_cast<float>(state.tick(c, data[i]));
            }
            states_[index] = state;
        }
    }

    void processMoving(const ChainBlock& block) {
        octave_.ramp(block);
        q_.ramp(block);
        gainDb_.ramp(block);
        const SvfCoefficients from = coefficients_;
        coefficients_ = design();
        const double step = 1.0 / block.frames;
        for (int channel = 0; channel < block.channels; ++channel) {
            const auto index = static_cast<size_t>(channel);
            float* data = block.data[index];
            SvfState& state = states_[index];
            for (int i = 0; i < block.frames; ++i) {
                data[i] = static_cast<float>(state.tick(between(from, coefficients_, (i + 1) * step), data[i]));
            }
        }
    }

    const ChainNodeKind kind_;
    const double sampleRate_;
    Glide octave_;
    Glide q_;
    Glide gainDb_;
    SvfCoefficients coefficients_;
    std::array<SvfState, kChainMaxChannels> states_{};
};

// 所有声道按同一个增益压缩，左右位置不会晃。电平每隔几个样本看一次，中间走直线
class CompressorNode final : public ChainNode {
public:
    explicit CompressorNode(const ChainFormat& format)
        : stride_(std::max(4, static_cast<int>(std::lround(format.sampleRate / 12000.0)))), detectorRate_(format.sampleRate / stride_) {
        reset();
    }

    void setParams(const ChainParams& params, bool snap) override {
        threshold_.set(params[0], snap);
        slope_.set(1.0f / params[1] - 1.0f, snap);
        attack_ = timeCoefficient(detectorRate_, params[2]);
        release_ = timeCoefficient(detectorRate_, params[3]);
        knee_.set(params[4], snap);
        makeup_.set(params[5], snap);
    }

    void reset() override {
        reductionDb_ = 0.0f;
        peak_ = 0.0f;
        left_ = stride_;
        gain_ = dbToGain(makeup_.value());
        step_ = 0.0f;
    }

    void process(const ChainBlock& block) override {
        threshold_.ramp(block);
        slope_.ramp(block);
        knee_.ramp(block);
        makeup_.ramp(block);
        for (int i = 0; i < block.frames; ++i) {
            for (int channel = 0; channel < block.channels; ++channel) {
                float& sample = block.data[static_cast<size_t>(channel)][i];
                peak_ = std::max(peak_, std::fabs(sample));
                sample *= gain_;
            }
            gain_ += step_;
            if (--left_ == 0) detect();
        }
    }

private:
    void detect() {
        const float target = reductionFor(gainToDb(peak_));
        reductionDb_ += (target - reductionDb_) * (target < reductionDb_ ? attack_ : release_);
        const float next = dbToGain(reductionDb_ + makeup_.value());
        step_ = (next - gain_) / static_cast<float>(stride_);
        peak_ = 0.0f;
        left_ = stride_;
    }

    float reductionFor(float inputDb) const {
        const float over = inputDb - threshold_.value();
        const float knee = knee_.value();
        if (knee > 0.0f && 2.0f * std::fabs(over) <= knee) {
            const float x = over + 0.5f * knee;
            return slope_.value() * x * x / (2.0f * knee);
        }
        return over > 0.0f ? slope_.value() * over : 0.0f;
    }

    const int stride_;
    const double detectorRate_;
    Glide threshold_;
    Glide slope_;
    Glide knee_;
    float attack_ = 1.0f;
    float release_ = 1.0f;
    Glide makeup_;
    float reductionDb_ = 0.0f;
    float peak_ = 0.0f;
    float gain_ = 1.0f;
    float step_ = 0.0f;
    int left_ = 1;
};

class LimiterNode final : public ChainNode {
public:
    explicit LimiterNode(const ChainFormat& format) {
        limiter_.configure(format.sampleRate);
    }

    void setParams(const ChainParams& params, bool snap) override {
        limiter_.setParams(dbToGain(params[0]), params[1], snap);
    }

    void reset() override {
        limiter_.reset();
    }

    void process(const ChainBlock& block) override {
        limiter_.process(block);
    }

private:
    PeakLimiter limiter_;
};

// 有理函数形状的软削波：驱动为 0 时原样通过，越大越饱满，满幅永远不超过满幅
class SaturationNode final : public ChainNode {
public:
    void setParams(const ChainParams& params, bool snap) override {
        amount_.set(dbToGain(params[0]) - 1.0f, snap);
    }

    void reset() override {}

    void process(const ChainBlock& block) override {
        const auto amount = amount_.ramp(block);
        if (amount.start == 0.0f && amount.end == 0.0f) return;
        // 小声的部分会被抬起来，按驱动量的一半收回，听起来音量差不多
        const float from = 1.0f / std::sqrt(1.0f + amount.start);
        const float level = (1.0f / std::sqrt(1.0f + amount.end) - from) / static_cast<float>(block.frames);
        for (int channel = 0; channel < block.channels; ++channel) {
            float* data = block.data[static_cast<size_t>(channel)];
            for (int i = 0; i < block.frames; ++i) {
                const float k = amount.at(i);
                const float x = data[i];
                data[i] = x * (1.0f + k) / (1.0f + k * std::fabs(x)) * (from + level * static_cast<float>(i + 1));
            }
        }
    }

private:
    Glide amount_;
};

class TremoloNode final : public ChainNode {
public:
    explicit TremoloNode(const ChainFormat& format) : sampleRate_(format.sampleRate) {}

    void setParams(const ChainParams& params, bool snap) override {
        rate_.set(params[0], snap);
        depth_.set(params[1], snap);
        spread_.set(params[2] * static_cast<float>(kPi), snap);
    }

    void reset() override {
        oscillator_.reset();
    }

    void process(const ChainBlock& block) override {
        const auto rate = rate_.ramp(block);
        const auto depth = depth_.ramp(block);
        const auto spread = spread_.ramp(block);
        oscillator_.prepare(sampleRate_, rate.midpoint());
        const float cosStart = std::cos(spread.start);
        const float sinStart = std::sin(spread.start);
        const float cosStep = (std::cos(spread.end) - cosStart) / static_cast<float>(block.frames);
        const float sinStep = (std::sin(spread.end) - sinStart) / static_cast<float>(block.frames);
        for (int i = 0; i < block.frames; ++i) {
            const float c = oscillator_.cosine();
            const float s = oscillator_.sine();
            oscillator_.advance();
            const float at = static_cast<float>(i + 1);
            const float shifted = c * (cosStart + cosStep * at) - s * (sinStart + sinStep * at);
            const float amount = depth.at(i);
            const float first = 1.0f - amount * (0.5f - 0.5f * c);
            const float second = 1.0f - amount * (0.5f - 0.5f * shifted);
            // 声道按左右交替，单数是右边那一侧
            for (int channel = 0; channel < block.channels; ++channel) {
                block.data[static_cast<size_t>(channel)][i] *= (channel & 1) != 0 ? second : first;
            }
        }
    }

private:
    const double sampleRate_;
    Oscillator oscillator_;
    Glide rate_;
    Glide depth_;
    Glide spread_;
};

} // namespace

std::unique_ptr<ChainNode> makeToneNode(ChainNodeKind kind, const ChainFormat& format) {
    switch (kind) {
        case ChainNodeKind::Gain:
            return std::make_unique<GainNode>();
        case ChainNodeKind::Compressor:
            return std::make_unique<CompressorNode>(format);
        case ChainNodeKind::Limiter:
            return std::make_unique<LimiterNode>(format);
        case ChainNodeKind::Saturation:
            return std::make_unique<SaturationNode>();
        case ChainNodeKind::Tremolo:
            return std::make_unique<TremoloNode>(format);
        default:
            return std::make_unique<FilterNode>(kind, format);
    }
}

void PeakLimiter::configure(double sampleRate) {
    sampleRate_ = sampleRate;
    holdFrames_ = framesFor(sampleRate, 12.0);
    reset();
}

void PeakLimiter::setParams(float ceiling, float releaseMs, bool snap) {
    // 上一次移动时记下的峰值早就过时了
    if (ceiling_.settled()) peak_ = lastPeak_ = 0.0f;
    ceiling_.set(ceiling, snap);
    release_ = timeCoefficient(sampleRate_, releaseMs);
}

void PeakLimiter::reset() {
    gain_ = 1.0f;
    held_ = 0;
    peak_ = lastPeak_ = 0.0f;
}

float PeakLimiter::takeMinGain() {
    const float lowest = minGain_;
    minGain_ = 1.0f;
    return lowest;
}

// 返回这一段之前的最近峰值，再把这一段记下来
float PeakLimiter::listen(float highest, int frames) {
    const float recent = std::max(peak_, lastPeak_);
    peak_ = std::max(peak_, highest);
    peakFrames_ += frames;
    if (peakFrames_ >= holdFrames_) {
        lastPeak_ = peak_;
        peak_ = 0.0f;
        peakFrames_ = 0;
    }
    return recent;
}

void PeakLimiter::process(const ChainBlock& block) {
    const bool moving = !ceiling_.settled();
    const auto ceiling = ceiling_.ramp(block);
    // 绝大多数时候一个样本都没越线，先整段看一遍最大值
    float highest = 0.0f;
    for (int channel = 0; channel < block.channels; ++channel) {
        const float* data = block.data[static_cast<size_t>(channel)];
        for (int i = 0; i < block.frames; ++i) {
            highest = std::max(highest, std::fabs(data[i]));
        }
    }
    // 上限移动时增益要跟着它一路走。只在波峰越线时才压，每个波峰都会被削出一个折角
    float recent = moving ? listen(highest, block.frames) : 0.0f;
    if (gain_ == 1.0f && std::max(recent, highest) <= std::min(ceiling.start, ceiling.end)) return;
    for (int i = 0; i < block.frames; ++i) {
        const float limit = ceiling.at(i);
        float level = recent;
        for (int channel = 0; channel < block.channels; ++channel) {
            level = std::max(level, std::fabs(block.data[static_cast<size_t>(channel)][i]));
        }
        if (moving) recent = level;
        const float allowed = level > limit ? limit / level : 1.0f;
        if (allowed <= gain_) {
            gain_ = allowed;
            held_ = holdFrames_;
        } else if (held_ > 0) {
            --held_;
        } else {
            gain_ = std::min(allowed, gain_ + (1.0f - gain_) * release_);
            if (gain_ > 0.99999f) gain_ = 1.0f;
        }
        minGain_ = std::min(minGain_, gain_);
        for (int channel = 0; channel < block.channels; ++channel) {
            float& sample = block.data[static_cast<size_t>(channel)][i];
            sample = clampf(sample * gain_, -limit, limit);
        }
    }
}

} // namespace neri::dsp
