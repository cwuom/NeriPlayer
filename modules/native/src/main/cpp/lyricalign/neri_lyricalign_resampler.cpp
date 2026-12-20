#include "lyricalign/neri_lyricalign_resampler.h"

#include <algorithm>
#include <cmath>
#include <numeric>

namespace neri::lyricalign {
namespace {

constexpr int kMinRate = 8000;
constexpr int kMaxRate = 768000;
constexpr int kMaxPhases = 512;
/** 滤波器一侧有多少个过零点，越多过渡带越窄；训练用的重采样保留到 7.3 kHz，这里要接近它 */
constexpr int kZeroCrossings = 32;
constexpr double kPassband = 0.95;
/** 点积分成几路同时累加，滤波器长度是它的倍数 */
constexpr int kLanes = 16;
constexpr double kKaiserBeta = 8.0;
constexpr double kPi = 3.14159265358979323846;

double bessel0(double x) {
    double sum = 1.0;
    double term = 1.0;
    for (int k = 1; term > sum * 1e-12; ++k) {
        term *= (x / (2 * k)) * (x / (2 * k));
        sum += term;
    }
    return sum;
}

double sinc(double x) {
    return std::fabs(x) < 1e-9 ? 1.0 : std::sin(kPi * x) / (kPi * x);
}

/**
 * 浮点加法换了顺序结果就不同，编译器不会自己把它向量化，所以写明分几路。
 * 乘加要几个周期才出结果，路数少了处理器只能干等
 */
float dot(const float* __restrict a, const float* __restrict b, int count) {
    float lanes[kLanes] = {};
    for (int i = 0; i < count; i += kLanes) {
        for (int lane = 0; lane < kLanes; ++lane) {
            lanes[lane] += a[i + lane] * b[i + lane];
        }
    }
    for (int half = kLanes / 2; half > 0; half /= 2) {
        for (int lane = 0; lane < half; ++lane) {
            lanes[lane] += lanes[lane + half];
        }
    }
    return lanes[0];
}

} // namespace

Resampler::Resampler(int sourceRate) {
    if (sourceRate < kMinRate || sourceRate > kMaxRate) {
        return;
    }
    const int divisor = std::gcd(sourceRate, kSampleRate);
    up_ = kSampleRate / divisor;
    down_ = sourceRate / divisor;
    if (up_ == down_) {
        return;
    }
    phases_ = std::min(up_, kMaxPhases);
    const double cutoff = kPassband * std::min(1.0, static_cast<double>(kSampleRate) / sourceRate);
    constexpr int kStep = kLanes / 2;
    const int half = (static_cast<int>(std::ceil(kZeroCrossings / cutoff)) + kStep - 1) / kStep * kStep;
    taps_ = 2 * half;
    table_.resize(static_cast<size_t>(phases_) * taps_);
    for (int phase = 0; phase < phases_; ++phase) {
        float* row = table_.data() + static_cast<size_t>(phase) * taps_;
        double sum = 0.0;
        for (int k = 0; k < taps_; ++k) {
            const double x = k - (half - 1) - static_cast<double>(phase) / phases_;
            const double edge = x / half;
            const double window = edge * edge < 1.0
                ? bessel0(kKaiserBeta * std::sqrt(1.0 - edge * edge)) / bessel0(kKaiserBeta)
                : 0.0;
            row[k] = static_cast<float>(sinc(cutoff * x) * window);
            sum += row[k];
        }
        for (int k = 0; k < taps_; ++k) {
            row[k] = static_cast<float>(row[k] / sum);
        }
    }
    pending_.assign(half - 1, 0.0f);
    base_ = -(half - 1);
}

void Resampler::push(const float* input, int count, std::vector<float>& out) {
    if (!valid() || count <= 0) {
        return;
    }
    if (taps_ == 0) {
        out.insert(out.end(), input, input + count);
        return;
    }
    pending_.insert(pending_.end(), input, input + count);
    received_ += count;
    drain(out, INT64_MAX);
}

void Resampler::flush(std::vector<float>& out) {
    if (taps_ == 0) {
        return;
    }
    pending_.insert(pending_.end(), taps_, 0.0f);
    drain(out, (received_ * up_ + down_ - 1) / down_);
}

void Resampler::drain(std::vector<float>& out, int64_t limit) {
    const int64_t available = base_ + static_cast<int64_t>(pending_.size());
    const int before = taps_ / 2 - 1;
    // 输出第 n 个样本落在输入的第 n * down / up 个，逐个累加，不用每次都做除法
    int64_t whole = produced_ * down_ / up_;
    int part = static_cast<int>(produced_ * down_ % up_);
    const int wholeStep = down_ / up_;
    const int partStep = down_ % up_;
    while (produced_ < limit && whole - before + taps_ <= available) {
        const int phase = phases_ == up_ ? part : static_cast<int>(static_cast<int64_t>(part) * phases_ / up_);
        out.push_back(dot(table_.data() + static_cast<size_t>(phase) * taps_, pending_.data() + (whole - before - base_), taps_));
        ++produced_;
        whole += wholeStep;
        part += partStep;
        if (part >= up_) {
            part -= up_;
            ++whole;
        }
    }
    const int64_t used = std::clamp<int64_t>(whole - before - base_, 0, static_cast<int64_t>(pending_.size()));
    pending_.erase(pending_.begin(), pending_.begin() + used);
    base_ += used;
}

} // namespace neri::lyricalign
