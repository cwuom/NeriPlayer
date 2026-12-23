#include "dsp/neri_dsp_chain_parts.h"

namespace neri::dsp {
namespace {

constexpr double kMaxChorusMs = 45.0;
constexpr double kDuckMs = 12.0;

// 有些参数中途改不了，先把这一环的声音淡下去，换好再淡回来
class Ducker {
public:
    void configure(double sampleRate) {
        step_ = 1.0f / static_cast<float>(framesFor(sampleRate, kDuckMs));
    }

    // 返回真时正好无声，可以换了
    bool silent(bool changing) const {
        return changing && gain_ <= 0.0f;
    }

    void snap() {
        gain_ = 1.0f;
    }

    float next(bool changing) {
        gain_ = clampf(gain_ + (changing ? -step_ : step_), 0.0f, 1.0f);
        return easeInOut(gain_);
    }

private:
    float step_ = 1.0f;
    float gain_ = 1.0f;
};

class DelayNode final : public ChainNode {
public:
    explicit DelayNode(const ChainFormat& format)
        : sampleRate_(format.sampleRate), lines_(std::min(2, format.channels)), fadeFrames_(framesFor(format.sampleRate, 40.0)) {
        for (int i = 0; i < lines_; ++i) {
            delays_[static_cast<size_t>(i)].resize(framesFor(sampleRate_, kMaxDelayMs));
        }
    }

    void setParams(const ChainParams& params, bool snap) override {
        wanted_ = framesFor(sampleRate_, params[0]);
        feedback_.set(params[1], snap);
        tone_.set(onePoleCoefficient(sampleRate_, params[2]), snap);
        cross_.set(lines_ > 1 ? params[3] : 0.0f, snap);
        if (snap) settle();
    }

    void reset() override {
        for (int i = 0; i < lines_; ++i) {
            delays_[static_cast<size_t>(i)].reset();
        }
        low_.fill(0.0f);
        settle();
    }

    void process(const ChainBlock& block) override {
        const auto feedback = feedback_.ramp(block);
        const auto tone = tone_.ramp(block);
        const auto cross = cross_.ramp(block);
        if (fade_ >= fadeFrames_ && wanted_ != time_) {
            previous_ = time_;
            time_ = wanted_;
            fade_ = 0;
        }
        const float fadeStep = 1.0f / static_cast<float>(fadeFrames_);
        for (int i = 0; i < block.frames; ++i) {
            // 改延迟时间时在两个读取点之间过渡，不会像磁带变速那样跑调
            const float blend = fade_ < fadeFrames_ ? easeInOut(static_cast<float>(++fade_) * fadeStep) : 1.0f;
            std::array<float, 2> wet{};
            for (int c = 0; c < lines_; ++c) {
                const auto index = static_cast<size_t>(c);
                const float now = delays_[index].read(time_);
                wet[index] = blend < 1.0f ? now * blend + delays_[index].read(previous_) * (1.0f - blend) : now;
                low_[index] += tone.at(i) * (wet[index] - low_[index]);
            }
            const float swap = cross.at(i);
            const float amount = feedback.at(i);
            for (int c = 0; c < lines_; ++c) {
                const auto index = static_cast<size_t>(c);
                const float other = low_[lines_ > 1 ? 1 - index : index];
                float* data = block.data[index];
                delays_[index].push(data[i] + amount * (low_[index] + swap * (other - low_[index])));
                data[i] = wet[index];
            }
        }
    }

private:
    void settle() {
        time_ = wanted_;
        previous_ = wanted_;
        fade_ = fadeFrames_;
    }

    const double sampleRate_;
    const int lines_;
    const int fadeFrames_;
    std::array<DelayLine, 2> delays_;
    std::array<float, 2> low_{};
    Glide feedback_;
    Glide tone_;
    Glide cross_;
    int wanted_ = 1;
    int time_ = 1;
    int previous_ = 1;
    int fade_ = 0;
};

class ChorusNode final : public ChainNode {
public:
    explicit ChorusNode(const ChainFormat& format) : sampleRate_(format.sampleRate), lines_(std::min(2, format.channels)) {
        for (int i = 0; i < lines_; ++i) {
            delays_[static_cast<size_t>(i)].resize(framesFor(sampleRate_, kMaxChorusMs));
        }
    }

    void setParams(const ChainParams& params, bool snap) override {
        const float perMs = static_cast<float>(sampleRate_ * 0.001);
        rate_.set(params[0], snap);
        depth_.set(params[1] * perMs, snap);
        delay_.set(params[2] * perMs, snap);
        feedback_.set(params[3], snap);
    }

    void reset() override {
        for (int i = 0; i < lines_; ++i) {
            delays_[static_cast<size_t>(i)].reset();
        }
        oscillator_.reset();
    }

    void process(const ChainBlock& block) override {
        const auto rate = rate_.ramp(block);
        const auto depth = depth_.ramp(block);
        const auto base = delay_.ramp(block);
        const auto feedback = feedback_.ramp(block);
        oscillator_.prepare(sampleRate_, rate.midpoint());
        for (int i = 0; i < block.frames; ++i) {
            const std::array<float, 2> waves = {oscillator_.cosine(), oscillator_.sine()};
            oscillator_.advance();
            for (int c = 0; c < lines_; ++c) {
                const auto index = static_cast<size_t>(c);
                const float wet = read(delays_[index], base.at(i) + depth.at(i) * (0.5f - 0.5f * waves[index]));
                float* data = block.data[index];
                delays_[index].push(data[i] + feedback.at(i) * wet);
                data[i] = wet;
            }
        }
    }

private:
    static float read(const DelayLine& line, float frames) {
        const float position = std::max(1.0f, frames);
        const int whole = static_cast<int>(position);
        const float fraction = position - static_cast<float>(whole);
        const float near = line.read(whole);
        return near + fraction * (line.read(whole + 1) - near);
    }

    const double sampleRate_;
    const int lines_;
    std::array<DelayLine, 2> delays_;
    Oscillator oscillator_;
    Glide rate_;
    Glide depth_;
    Glide delay_;
    Glide feedback_;
};

constexpr int kReverbLines = 8;
constexpr std::array<double, kReverbLines> kReverbLineMs = {29.7, 37.1, 41.1, 43.7, 53.3, 59.9, 67.7, 73.1};
constexpr std::array<double, 4> kDiffuserMs = {4.7, 3.6, 12.7, 9.3};
constexpr double kMinRoomScale = 0.35;
constexpr double kMaxRoomScale = 1.6;

double roomScale(float size) {
    return kMinRoomScale + (kMaxRoomScale - kMinRoomScale) * static_cast<double>(size);
}

// 八条延迟线互相反馈的房间混响；衰减时间按秒给，换房间大小时长短不变
class ReverbNode final : public ChainNode {
public:
    explicit ReverbNode(const ChainFormat& format) : sampleRate_(format.sampleRate), sides_(std::min(2, format.channels)) {
        for (size_t line = 0; line < lines_.size(); ++line) {
            lines_[line].resize(framesFor(sampleRate_, kReverbLineMs[line] * kMaxRoomScale));
        }
        for (size_t side = 0; side < diffusers_.size(); ++side) {
            for (size_t stage = 0; stage < diffusers_[side].size(); ++stage) {
                // 左右的长度错开一点，两边才不会听起来是同一个声音
                diffuserFrames_[side][stage] = framesFor(sampleRate_, kDiffuserMs[stage] * (side == 0 ? 1.0 : 1.07));
                diffusers_[side][stage].resize(diffuserFrames_[side][stage]);
            }
            preDelays_[side].resize(framesFor(sampleRate_, kMaxPreDelayMs));
        }
        lowCut_ = onePoleCoefficient(sampleRate_, 90.0);
        ducker_.configure(sampleRate_);
    }

    void setParams(const ChainParams& params, bool snap) override {
        decay_.set(std::log2(params[0]), snap);
        damping_.set(params[2], snap);
        width_.set(params[4], snap);
        wantedSize_ = params[1];
        wantedPreDelay_ = static_cast<int>(std::lround(sampleRate_ * params[3] * 0.001));
        if (snap) {
            applyRoom();
            applyDecay();
        }
    }

    void reset() override {
        clearLines();
        for (auto& line : preDelays_) line.reset();
        lows_.fill(0.0f);
        applyRoom();
        applyDecay();
        ducker_.snap();
    }

    void process(const ChainBlock& block) override {
        const bool changing = size_ != wantedSize_ || preDelay_ != wantedPreDelay_;
        if (ducker_.silent(changing)) {
            clearLines();
            applyRoom();
            applyDecay();
            run(block, false);
            return;
        }
        run(block, changing);
    }

private:
    void clearLines() {
        for (auto& line : lines_) line.reset();
        for (auto& side : diffusers_) {
            for (auto& stage : side) stage.reset();
        }
        damped_.fill(0.0f);
    }

    void applyRoom() {
        size_ = wantedSize_;
        preDelay_ = wantedPreDelay_;
        for (size_t line = 0; line < lengths_.size(); ++line) {
            lengths_[line] = framesFor(sampleRate_, kReverbLineMs[line] * roomScale(size_));
        }
    }

    // 衰减时间和高频吸收落到算式里的样子，变化时在一段之内走直线
    struct Decay {
        std::array<float, kReverbLines> gains{};
        float level = 0.0f;
        float damping = 1.0f;
    };

    Decay designDecay() const {
        Decay result;
        const double seconds = std::exp2(static_cast<double>(decay_.value()));
        double energy = 0.0;
        for (size_t line = 0; line < result.gains.size(); ++line) {
            const double gain = std::pow(10.0, -3.0 * lengths_[line] / (seconds * sampleRate_));
            result.gains[line] = static_cast<float>(gain);
            energy += gain * gain / kReverbLines;
        }
        // 持续的声音进来时，湿声和原来的声音差不多响，衰减时间再长也不会越积越大
        result.level = static_cast<float>(std::sqrt(1.0 - energy));
        result.damping = onePoleCoefficient(sampleRate_, 18000.0 * std::pow(0.06, static_cast<double>(damping_.value())));
        return result;
    }

    void applyDecay() {
        now_ = designDecay();
    }

    float diffuse(size_t side, float input) {
        for (size_t stage = 0; stage < diffusers_[side].size(); ++stage) {
            DelayLine& line = diffusers_[side][stage];
            const float delayed = line.read(diffuserFrames_[side][stage]);
            const float fed = input + 0.6f * delayed;
            line.push(fed);
            input = delayed - 0.6f * fed;
        }
        return input;
    }

    void run(const ChainBlock& block, bool changing) {
        const bool moving = !decay_.settled() || !damping_.settled();
        decay_.ramp(block);
        damping_.ramp(block);
        const auto width = width_.ramp(block);
        const Decay target = moving ? designDecay() : now_;
        const Decay step = stepTo(target, 1.0f / static_cast<float>(block.frames));
        std::array<float, kReverbLines> taps{};
        for (int i = 0; i < block.frames; ++i) {
            now_.level += step.level;
            now_.damping += step.damping;
            const float gate = ducker_.next(changing);
            std::array<float, 2> input{};
            for (size_t side = 0; side < input.size(); ++side) {
                const float raw = block.data[sides_ > 1 ? side : 0][i];
                lows_[side] += lowCut_ * (raw - lows_[side]);
                preDelays_[side].push(raw - lows_[side]);
                input[side] = diffuse(side, preDelays_[side].read(preDelay_ + 1) * gate);
            }
            float sum = 0.0f;
            for (size_t line = 0; line < taps.size(); ++line) {
                const float tap = lines_[line].read(lengths_[line]);
                now_.gains[line] += step.gains[line];
                damped_[line] += now_.damping * (tap - damped_[line]);
                taps[line] = damped_[line] * now_.gains[line];
                sum += taps[line];
            }
            sum *= 2.0f / kReverbLines;
            for (size_t line = 0; line < taps.size(); ++line) {
                lines_[line].push(input[line & 1u] * 0.5f + taps[line] - sum);
            }
            const float left = (taps[0] - taps[2] + taps[4] - taps[6]) * now_.level * gate;
            const float right = (taps[1] - taps[3] + taps[5] - taps[7]) * now_.level * gate;
            const float mid = 0.5f * (left + right);
            const float side = 0.5f * (left - right) * width.at(i);
            block.data[0][i] = sides_ > 1 ? mid + side : mid;
            if (sides_ > 1) block.data[1][i] = mid - side;
        }
        now_ = target;
    }

    Decay stepTo(const Decay& target, float share) const {
        Decay step;
        for (size_t line = 0; line < step.gains.size(); ++line) {
            step.gains[line] = (target.gains[line] - now_.gains[line]) * share;
        }
        step.level = (target.level - now_.level) * share;
        step.damping = (target.damping - now_.damping) * share;
        return step;
    }

    const double sampleRate_;
    const int sides_;
    std::array<DelayLine, kReverbLines> lines_;
    std::array<int, kReverbLines> lengths_{};
    std::array<float, kReverbLines> damped_{};
    std::array<std::array<DelayLine, kDiffuserMs.size()>, 2> diffusers_;
    std::array<std::array<int, kDiffuserMs.size()>, 2> diffuserFrames_{};
    std::array<DelayLine, 2> preDelays_;
    std::array<float, 2> lows_{};
    Ducker ducker_;
    Glide decay_;
    Glide damping_;
    Glide width_;
    float size_ = 0.0f;
    float wantedSize_ = 0.0f;
    int preDelay_ = 0;
    int wantedPreDelay_ = 0;
    float lowCut_ = 0.0f;
    Decay now_;
};

} // namespace

std::unique_ptr<ChainNode> makeSpaceNode(ChainNodeKind kind, const ChainFormat& format) {
    if (kind == ChainNodeKind::Delay) return std::make_unique<DelayNode>(format);
    if (kind == ChainNodeKind::Chorus) return std::make_unique<ChorusNode>(format);
    return std::make_unique<ReverbNode>(format);
}

size_t chainNodeBytes(ChainNodeKind kind, const ChainFormat& format) {
    const size_t sides = static_cast<size_t>(std::min(2, format.channels));
    if (kind == ChainNodeKind::Delay) return sides * lineBytes(framesFor(format.sampleRate, kMaxDelayMs));
    if (kind == ChainNodeKind::Chorus) return sides * lineBytes(framesFor(format.sampleRate, kMaxChorusMs));
    if (kind != ChainNodeKind::Reverb) return 0;
    size_t total = 2 * lineBytes(framesFor(format.sampleRate, kMaxPreDelayMs));
    for (const double ms : kReverbLineMs) total += lineBytes(framesFor(format.sampleRate, ms * kMaxRoomScale));
    for (const double ms : kDiffuserMs) total += 2 * lineBytes(framesFor(format.sampleRate, ms * 1.07));
    return total;
}

} // namespace neri::dsp
