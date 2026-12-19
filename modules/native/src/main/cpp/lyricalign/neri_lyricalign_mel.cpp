#include "lyricalign/neri_lyricalign_mel.h"

#include <algorithm>
#include <cmath>

namespace neri::lyricalign {
namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr double kLowestHz = 30.0;
constexpr double kHighestHz = 7800.0;
constexpr double kTargetRms = 0.1;
constexpr double kRmsFloor = 1e-6;
constexpr float kPowerFloor = 1e-6f;

/** 对数能量存成 16 位，从这个数开始，一格 1/1024。再安静的歌放大以后，低于它的也还在 kPowerFloor 以下 */
constexpr float kLowestLogPower = -40.0f;
constexpr float kLogPowerStep = 1.0f / 1024;

/**
 * 第 k 帧的中心在第 160k + 80 个样本，400 点的窗从 160k - 120 开始
 * 第 -1 帧也会碰到开头的声音，所以从它算起，前面垫上静音
 */
constexpr int kFirstFrame = -1;
constexpr int kLeadingSilence = 280;

double melOf(double hz) {
    return 2595.0 * std::log10(1.0 + hz / 700.0);
}

uint16_t packPower(float power) {
    const float steps = (std::log(power) - kLowestLogPower) / kLogPowerStep + 0.5f;
    return static_cast<uint16_t>(std::clamp(steps, 0.0f, 65535.0f));
}

} // namespace

MelRecorder::MelRecorder(int sourceRate)
    : resampler_(sourceRate), fft_(kFftSize), pending_(kLeadingSilence, 0.0f) {
    for (int i = 0; i < kWindow; ++i) {
        hann_[i] = static_cast<float>(0.5 - 0.5 * std::cos(2.0 * kPi * i / kWindow));
    }
    const double low = melOf(kLowestHz);
    const double step = (melOf(kHighestHz) - low) / (kMelBands + 1);
    for (int band = 0; band < kMelBands; ++band) {
        const double left = low + step * band;
        Band& target = bands_[band];
        target.firstWeight = static_cast<int>(weights_.size());
        for (int bin = 0; bin <= kFftSize / 2; ++bin) {
            const double position = (melOf(static_cast<double>(bin) * kSampleRate / kFftSize) - left) / step;
            const double weight = std::min(position, 2.0 - position);
            if (weight <= 0.0) {
                continue;
            }
            if (target.count == 0) {
                target.firstBin = bin;
            }
            weights_.push_back(static_cast<float>(weight));
            ++target.count;
        }
    }
}

void MelRecorder::push(const float* mono, int count) {
    resampled_.clear();
    resampler_.push(mono, count, resampled_);
    // 解码器给出的浮点声音里偶尔有坏的样本，一个就会毁掉整首的响度
    std::replace_if(resampled_.begin(), resampled_.end(), [](float sample) { return !std::isfinite(sample); }, 0.0f);
    samples_ += static_cast<int64_t>(resampled_.size());
    absorb(resampled_.data(), resampled_.size());
}

void MelRecorder::finish() {
    resampled_.clear();
    resampler_.flush(resampled_);
    samples_ += static_cast<int64_t>(resampled_.size());
    // 再补一段静音，让最后几帧也凑满一个窗
    resampled_.resize(resampled_.size() + kWindow + kHop, 0.0f);
    absorb(resampled_.data(), resampled_.size());
}

int MelRecorder::windowCount() const {
    const int64_t core = static_cast<int64_t>(kCoreMelFrames) * kHop;
    return static_cast<int>((samples_ + core - 1) / core);
}

void MelRecorder::absorb(const float* resampled, size_t count) {
    for (size_t i = 0; i < count; ++i) {
        energy_ += static_cast<double>(resampled[i]) * resampled[i];
    }
    pending_.insert(pending_.end(), resampled, resampled + count);
    size_t start = 0;
    for (; start + kWindow <= pending_.size(); start += kHop) {
        analyzeFrame(pending_.data() + start);
    }
    pending_.erase(pending_.begin(), pending_.begin() + static_cast<std::ptrdiff_t>(start));
}

void MelRecorder::analyzeFrame(const float* samples) {
    std::array<float, kFftSize> padded{};
    std::array<float, kFftSize / 2 + 1> re;
    std::array<float, kFftSize / 2 + 1> im;
    for (int i = 0; i < kWindow; ++i) {
        padded[i + (kFftSize - kWindow) / 2] = samples[i] * hann_[i];
    }
    fft_.forward(padded.data(), re.data(), im.data());
    for (size_t bin = 0; bin < re.size(); ++bin) {
        re[bin] = re[bin] * re[bin] + im[bin] * im[bin];
    }

    const auto slot = static_cast<size_t>(frames_ % kBlockFrames);
    if (slot == 0) {
        blocks_.emplace_back(static_cast<size_t>(kBlockFrames) * kMelBands);
    }
    uint16_t* target = blocks_.back().data() + slot * kMelBands;
    for (int band = 0; band < kMelBands; ++band) {
        const Band& shape = bands_[band];
        float sum = 0.0f;
        for (int i = 0; i < shape.count; ++i) {
            sum += re[shape.firstBin + i] * weights_[shape.firstWeight + i];
        }
        target[band] = packPower(sum);
    }
    ++frames_;
}

const uint16_t* MelRecorder::frame(int64_t index) const {
    const int64_t stored = index - kFirstFrame;
    if (stored < 0 || stored >= frames_) {
        return nullptr;
    }
    return blocks_[static_cast<size_t>(stored / kBlockFrames)].data() + stored % kBlockFrames * kMelBands;
}

void MelRecorder::releaseBefore(int index) {
    const int64_t first = static_cast<int64_t>(index) * kCoreMelFrames - kContextMelFrames - kFirstFrame;
    const auto unused = std::min<int64_t>(first / kBlockFrames, static_cast<int64_t>(blocks_.size()));
    for (int64_t block = 0; block < unused; ++block) {
        std::vector<uint16_t>().swap(blocks_[static_cast<size_t>(block)]);
    }
}

void MelRecorder::window(int index, float* out) const {
    const double rms = std::sqrt(energy_ / static_cast<double>(std::max<int64_t>(samples_, 1)));
    const double gain = kTargetRms / (rms + kRmsFloor);
    const float floor = std::log(kPowerFloor);
    const auto lowest = static_cast<float>(kLowestLogPower + 2.0 * std::log(gain));
    const auto shown = [floor](float logPower) { return (std::max(logPower, floor) + 4.0f) / 4.0f; };
    const int64_t first = static_cast<int64_t>(index) * kCoreMelFrames - kContextMelFrames;
    for (int t = 0; t < kWindowMelFrames; ++t) {
        const uint16_t* power = frame(first + t);
        for (int band = 0; band < kMelBands; ++band) {
            out[static_cast<size_t>(band) * kWindowMelFrames + t] =
                power == nullptr ? shown(floor) : shown(lowest + kLogPowerStep * static_cast<float>(power[band]));
        }
    }
}

} // namespace neri::lyricalign
