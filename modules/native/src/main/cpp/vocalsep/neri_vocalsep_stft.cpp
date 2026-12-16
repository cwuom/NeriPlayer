#include "vocalsep/neri_vocalsep_stft.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace neri::vocalsep {

namespace {

constexpr double kTwoPi = 6.283185307179586476925286766559;
// 一次处理这么多帧再转置，频谱按频点连续写入时每次正好写满一条缓存行
constexpr int kBlockFrames = 16;
constexpr float kEnvelopeFloor = 1e-11f;

bool layoutIsUsable(const StftLayout& layout) {
    if (layout.fftSize < 16 || layout.hop <= 0 || layout.frames < 2) {
        return false;
    }
    if (layout.bins <= 0 || layout.bins > layout.fftSize / 2) {
        return false;
    }
    // 反射填充要求窗口比半个 FFT 长
    return (layout.frames - 1) * layout.hop > layout.fftSize / 2;
}

} // namespace

WindowCodec::WindowCodec(const StftLayout& layout) : layout_(layout), fft_(layout.fftSize) {
    if (!fft_.valid() || !layoutIsUsable(layout)) {
        return;
    }
    valid_ = true;
    windowFrames_ = (layout.frames - 1) * layout.hop;
    spectrumSize_ = static_cast<size_t>(kPlanes) * layout.bins * layout.frames;
    rowStride_ = layout.fftSize / 2 + 1;

    window_.resize(static_cast<size_t>(layout.fftSize));
    for (int n = 0; n < layout.fftSize; ++n) {
        window_[static_cast<size_t>(n)] = static_cast<float>(0.5 - 0.5 * std::cos(kTwoPi * n / layout.fftSize));
    }

    const size_t paddedSize = static_cast<size_t>(windowFrames_ + layout.fftSize);
    padded_.resize(paddedSize);
    frame_.resize(static_cast<size_t>(layout.fftSize));
    blockRe_.resize(static_cast<size_t>(kBlockFrames) * rowStride_);
    blockIm_.resize(static_cast<size_t>(kBlockFrames) * rowStride_);

    // 各帧窗函数平方的叠加，逆变换时用来还原幅度
    std::vector<double> envelope(paddedSize, 0.0);
    for (int t = 0; t < layout.frames; ++t) {
        const size_t start = static_cast<size_t>(t) * layout.hop;
        for (int n = 0; n < layout.fftSize; ++n) {
            const double w = window_[static_cast<size_t>(n)];
            envelope[start + n] += w * w;
        }
    }
    inverseEnvelope_.resize(static_cast<size_t>(windowFrames_));
    const size_t pad = static_cast<size_t>(layout.fftSize / 2);
    for (int i = 0; i < windowFrames_; ++i) {
        const double value = envelope[pad + i];
        inverseEnvelope_[static_cast<size_t>(i)] = value > kEnvelopeFloor ? static_cast<float>(1.0 / value) : 0.0f;
    }
}

float WindowCodec::loudnessGain(const float* stereo) const {
    const size_t count = static_cast<size_t>(windowFrames_) * kChannels;
    double sum = 0.0;
    for (size_t i = 0; i < count; ++i) {
        sum += static_cast<double>(stereo[i]) * stereo[i];
    }
    const float rms = static_cast<float>(std::sqrt(sum / static_cast<double>(count)));
    return kTargetRms / std::max(rms, kRmsFloor);
}

void WindowCodec::loadPadded(const float* stereo, int channel, float gain) {
    const int pad = layout_.fftSize / 2;
    float* padded = padded_.data();
    for (int i = 0; i < windowFrames_; ++i) {
        padded[pad + i] = stereo[static_cast<size_t>(i) * kChannels + channel] * gain;
    }
    for (int i = 0; i < pad; ++i) {
        padded[i] = padded[2 * pad - i];
        padded[pad + windowFrames_ + i] = padded[pad + windowFrames_ - 2 - i];
    }
}

void WindowCodec::analyze(const float* stereo, float gain, float* spectrum) {
    const int frames = layout_.frames;
    const int bins = layout_.bins;
    const size_t planeSize = static_cast<size_t>(bins) * frames;
    const float* window = window_.data();
    float* frame = frame_.data();
    for (int channel = 0; channel < kChannels; ++channel) {
        loadPadded(stereo, channel, gain);
        float* planeRe = spectrum + planeSize * channel;
        float* planeIm = spectrum + planeSize * (kChannels + channel);
        for (int first = 0; first < frames; first += kBlockFrames) {
            const int count = std::min(kBlockFrames, frames - first);
            for (int b = 0; b < count; ++b) {
                const float* source = padded_.data() + static_cast<size_t>(first + b) * layout_.hop;
                for (int n = 0; n < layout_.fftSize; ++n) {
                    frame[n] = source[n] * window[n];
                }
                fft_.forward(frame, blockRe_.data() + static_cast<size_t>(b) * rowStride_,
                             blockIm_.data() + static_cast<size_t>(b) * rowStride_);
            }
            for (int bin = 0; bin < bins; ++bin) {
                float* targetRe = planeRe + static_cast<size_t>(bin) * frames + first;
                float* targetIm = planeIm + static_cast<size_t>(bin) * frames + first;
                for (int b = 0; b < count; ++b) {
                    targetRe[b] = blockRe_[static_cast<size_t>(b) * rowStride_ + bin];
                    targetIm[b] = blockIm_[static_cast<size_t>(b) * rowStride_ + bin];
                }
            }
        }
    }
}

void WindowCodec::synthesize(const float* spectrum, float scale, float* stereo) {
    const int frames = layout_.frames;
    const int bins = layout_.bins;
    const int pad = layout_.fftSize / 2;
    const size_t planeSize = static_cast<size_t>(bins) * frames;
    const float* window = window_.data();
    float* frame = frame_.data();
    for (int channel = 0; channel < kChannels; ++channel) {
        const float* planeRe = spectrum + planeSize * channel;
        const float* planeIm = spectrum + planeSize * (kChannels + channel);
        std::fill(padded_.begin(), padded_.end(), 0.0f);
        // 模型不输出的高频点按零处理
        std::fill(blockRe_.begin(), blockRe_.end(), 0.0f);
        std::fill(blockIm_.begin(), blockIm_.end(), 0.0f);
        for (int first = 0; first < frames; first += kBlockFrames) {
            const int count = std::min(kBlockFrames, frames - first);
            for (int bin = 0; bin < bins; ++bin) {
                const float* sourceRe = planeRe + static_cast<size_t>(bin) * frames + first;
                const float* sourceIm = planeIm + static_cast<size_t>(bin) * frames + first;
                for (int b = 0; b < count; ++b) {
                    blockRe_[static_cast<size_t>(b) * rowStride_ + bin] = sourceRe[b];
                    blockIm_[static_cast<size_t>(b) * rowStride_ + bin] = sourceIm[b];
                }
            }
            for (int b = 0; b < count; ++b) {
                fft_.inverse(blockRe_.data() + static_cast<size_t>(b) * rowStride_,
                             blockIm_.data() + static_cast<size_t>(b) * rowStride_, frame);
                float* target = padded_.data() + static_cast<size_t>(first + b) * layout_.hop;
                for (int n = 0; n < layout_.fftSize; ++n) {
                    target[n] += frame[n] * window[n];
                }
            }
        }
        const float* overlapped = padded_.data() + pad;
        const float* inverseEnvelope = inverseEnvelope_.data();
        for (int i = 0; i < windowFrames_; ++i) {
            stereo[static_cast<size_t>(i) * kChannels + channel] = overlapped[i] * inverseEnvelope[i] * scale;
        }
    }
}

} // namespace neri::vocalsep
