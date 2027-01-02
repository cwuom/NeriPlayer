#include "Leveller.h"

#include <algorithm>
#include <cmath>

namespace neri::ios {
namespace {

constexpr float kTargetRms = 0.12589254f; // -18 dBFS
constexpr float kSilenceRms = 0.00177828f;
constexpr float kMinGain = 0.25118864f;
constexpr float kPeakCeiling = 0.7943282f;
constexpr double kReductionSeconds = 0.25;
constexpr double kIncreaseSeconds = 4;
constexpr double kAttackSeconds = 0.005;
constexpr double kReleaseSeconds = 0.1;
constexpr double kMaxPriorSeconds = 120;
constexpr int kChannels = 2;

} // namespace

float Leveller::peakSafeGain(float peak) const {
    return peak <= 0 ? maxGain_ : std::min(kPeakCeiling / peak, maxGain_);
}

void Leveller::tune(float sourceGain, float maxGain) {
    sourceGain_ = sourceGain;
    maxGain_ = std::max(maxGain, 1.0f);
}

void Leveller::prepare(double sampleRate, int maxFrames, NeriLoudness prior) {
    sampleRate_ = sampleRate;
    envelope_.assign(static_cast<size_t>(maxFrames), 1.0f);
    sum_ = samples_ = freshSum_ = freshSamples_ = freshSeconds_ = 0;
    peak_ = freshPeak_ = 0;
    if (prior.rms > 0 && prior.seconds > 0) {
        samples_ = std::max(1.0, std::min<double>(prior.seconds, kMaxPriorSeconds) * sampleRate * kChannels);
        sum_ = static_cast<double>(prior.rms) * prior.rms * samples_;
        peak_ = prior.peak;
    }
    settle();
}

float Leveller::targetGain() const {
    // 还没有任何测量时只套用音源补偿，偏轻的音源第一下就能补上
    if (samples_ <= 0 || sum_ <= 0) return std::clamp(sourceGain_, kMinGain, maxGain_);
    const float rms = static_cast<float>(std::sqrt(sum_ / samples_));
    return std::clamp(std::min(kTargetRms / rms * sourceGain_, peakSafeGain(peak_)), kMinGain, maxGain_);
}

void Leveller::process(float *interleaved, int frames) {
    double sum = 0;
    float peak = 0;
    for (int i = 0; i < frames * kChannels; ++i) {
        const float value = interleaved[i];
        sum += static_cast<double>(value) * value;
        peak = std::max(peak, std::abs(value));
    }
    const int count = frames * kChannels;
    float target = gain_;
    // 静音段不参与统计，否则长前奏会把整首歌推得过响
    if (std::sqrt(sum / count) >= kSilenceRms) {
        sum_ += sum;
        samples_ += count;
        peak_ = std::max(peak_, peak);
        freshSum_ += sum;
        freshSamples_ += count;
        freshPeak_ = std::max(freshPeak_, peak);
        freshSeconds_ += frames / sampleRate_;
        target = targetGain();
    }
    const double seconds = target < gain_ ? kReductionSeconds : kIncreaseSeconds;
    const float next = gain_ + (target - gain_) * static_cast<float>(1 - std::exp(-frames / sampleRate_ / seconds));
    const float step = (next - gain_) / static_cast<float>(frames);
    for (int i = 0; i < frames; ++i) {
        const float loudest = std::max(std::abs(interleaved[2 * i]), std::abs(interleaved[2 * i + 1]));
        envelope_[static_cast<size_t>(i)] = std::min(gain_ + step * static_cast<float>(i + 1), peakSafeGain(loudest));
    }
    const auto slope = [this](double duration) { return static_cast<float>((maxGain_ - kMinGain) / std::max(1.0, sampleRate_ * duration)); };
    const float attack = slope(kAttackSeconds), release = slope(kReleaseSeconds);
    for (int i = frames - 2; i >= 0; --i) {
        const auto index = static_cast<size_t>(i);
        envelope_[index] = std::min(envelope_[index], envelope_[index + 1] + attack);
    }
    float previous = limiterGain_;
    for (int i = 0; i < frames; ++i) {
        previous = std::min(envelope_[static_cast<size_t>(i)], previous + release);
        envelope_[static_cast<size_t>(i)] = previous;
        interleaved[2 * i] *= previous;
        interleaved[2 * i + 1] *= previous;
    }
    gain_ = next;
    limiterGain_ = previous;
}

NeriLoudness Leveller::measured() const {
    if (freshSamples_ <= 0 || freshSum_ <= 0) return {0, 0, 0};
    return {static_cast<float>(std::sqrt(freshSum_ / freshSamples_)), freshPeak_, static_cast<float>(freshSeconds_)};
}

} // namespace neri::ios
