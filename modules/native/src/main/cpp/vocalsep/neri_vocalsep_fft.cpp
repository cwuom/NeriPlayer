#include "vocalsep/neri_vocalsep_fft.h"

#include <cmath>

namespace neri::vocalsep {

namespace {

constexpr double kTwoPi = 6.283185307179586476925286766559;
constexpr int kMinSize = 16;

bool isPowerOfTwo(int value) {
    return value > 0 && (value & (value - 1)) == 0;
}

} // namespace

RealFft::RealFft(int size) {
    if (size < kMinSize || !isPowerOfTwo(size)) {
        return;
    }
    size_ = size;
    half_ = size / 2;
    valid_ = true;

    // 每一级蝶形的旋转因子连续存放，内层循环才能被向量化
    stageCos_.reserve(static_cast<size_t>(half_));
    stageSin_.reserve(static_cast<size_t>(half_));
    for (int len = half_; len >= 8; len >>= 1) {
        const int pairs = len / 2;
        for (int j = 0; j < pairs; ++j) {
            const double angle = kTwoPi * j / len;
            stageCos_.push_back(static_cast<float>(std::cos(angle)));
            stageSin_.push_back(static_cast<float>(-std::sin(angle)));
        }
    }

    postCos_.resize(static_cast<size_t>(half_));
    postSin_.resize(static_cast<size_t>(half_));
    for (int k = 0; k < half_; ++k) {
        const double angle = kTwoPi * k / size_;
        postCos_[static_cast<size_t>(k)] = static_cast<float>(std::cos(angle));
        postSin_[static_cast<size_t>(k)] = static_cast<float>(std::sin(angle));
    }

    int bits = 0;
    while ((1 << bits) < half_) {
        ++bits;
    }
    reversed_.resize(static_cast<size_t>(half_));
    for (int k = 0; k < half_; ++k) {
        uint32_t value = 0;
        for (int bit = 0; bit < bits; ++bit) {
            if ((k >> bit) & 1) {
                value |= 1u << (bits - 1 - bit);
            }
        }
        reversed_[static_cast<size_t>(k)] = value;
    }

    workRe_.resize(static_cast<size_t>(half_));
    workIm_.resize(static_cast<size_t>(half_));
}

// 频域抽取的基 2 蝶形，输出是位反转序，由调用方按 reversed_ 取数
void RealFft::transform() {
    float* __restrict re = workRe_.data();
    float* __restrict im = workIm_.data();
    const float* cosTable = stageCos_.data();
    const float* sinTable = stageSin_.data();
    for (int len = half_; len >= 8; len >>= 1) {
        const int pairs = len / 2;
        for (int base = 0; base < half_; base += len) {
            float* __restrict upperRe = re + base;
            float* __restrict upperIm = im + base;
            float* __restrict lowerRe = upperRe + pairs;
            float* __restrict lowerIm = upperIm + pairs;
            for (int j = 0; j < pairs; ++j) {
                const float diffRe = upperRe[j] - lowerRe[j];
                const float diffIm = upperIm[j] - lowerIm[j];
                upperRe[j] += lowerRe[j];
                upperIm[j] += lowerIm[j];
                lowerRe[j] = diffRe * cosTable[j] - diffIm * sinTable[j];
                lowerIm[j] = diffRe * sinTable[j] + diffIm * cosTable[j];
            }
        }
        cosTable += pairs;
        sinTable += pairs;
    }
    // 最后两级的旋转因子只有 1 和 -i，合并成一次不带乘法的 4 点蝶形
    for (int base = 0; base < half_; base += 4) {
        const float evenRe = re[base] + re[base + 2];
        const float evenIm = im[base] + im[base + 2];
        const float oddRe = re[base + 1] + re[base + 3];
        const float oddIm = im[base + 1] + im[base + 3];
        const float diffRe = re[base] - re[base + 2];
        const float diffIm = im[base] - im[base + 2];
        const float turnRe = im[base + 1] - im[base + 3];
        const float turnIm = re[base + 3] - re[base + 1];
        re[base] = evenRe + oddRe;
        im[base] = evenIm + oddIm;
        re[base + 1] = evenRe - oddRe;
        im[base + 1] = evenIm - oddIm;
        re[base + 2] = diffRe + turnRe;
        im[base + 2] = diffIm + turnIm;
        re[base + 3] = diffRe - turnRe;
        im[base + 3] = diffIm - turnIm;
    }
}

void RealFft::forward(const float* in, float* re, float* im) {
    float* workRe = workRe_.data();
    float* workIm = workIm_.data();
    for (int j = 0; j < half_; ++j) {
        workRe[j] = in[2 * j];
        workIm[j] = in[2 * j + 1];
    }
    transform();

    const uint32_t* reversed = reversed_.data();
    const float zeroRe = workRe[0];
    const float zeroIm = workIm[0];
    re[0] = zeroRe + zeroIm;
    im[0] = 0.0f;
    re[half_] = zeroRe - zeroIm;
    im[half_] = 0.0f;
    for (int k = 1; k < half_; ++k) {
        const uint32_t a = reversed[k];
        const uint32_t b = reversed[half_ - k];
        const float evenRe = 0.5f * (workRe[a] + workRe[b]);
        const float evenIm = 0.5f * (workIm[a] - workIm[b]);
        const float diffRe = 0.5f * (workRe[a] - workRe[b]);
        const float diffIm = 0.5f * (workIm[a] + workIm[b]);
        const float c = postCos_[static_cast<size_t>(k)];
        const float s = postSin_[static_cast<size_t>(k)];
        re[k] = evenRe + c * diffIm - s * diffRe;
        im[k] = evenIm - c * diffRe - s * diffIm;
    }
}

void RealFft::inverse(const float* re, const float* im, float* out) {
    float* workRe = workRe_.data();
    float* workIm = workIm_.data();
    // 交换实部和虚部后做正变换，再交换回来，就是逆变换
    // 实数信号的直流和最高频点没有虚部，输入里即使有值也忽略（与 irfft 一致）
    workIm[0] = 0.5f * (re[0] + re[half_]);
    workRe[0] = 0.5f * (re[0] - re[half_]);
    for (int k = 1; k < half_; ++k) {
        const int mirror = half_ - k;
        const float evenRe = 0.5f * (re[k] + re[mirror]);
        const float evenIm = 0.5f * (im[k] - im[mirror]);
        const float diffRe = 0.5f * (re[k] - re[mirror]);
        const float diffIm = 0.5f * (im[k] + im[mirror]);
        const float c = postCos_[static_cast<size_t>(k)];
        const float s = postSin_[static_cast<size_t>(k)];
        const float oddRe = c * diffRe - s * diffIm;
        const float oddIm = c * diffIm + s * diffRe;
        workIm[k] = evenRe - oddIm;
        workRe[k] = evenIm + oddRe;
    }
    transform();

    const uint32_t* reversed = reversed_.data();
    const float scale = 1.0f / static_cast<float>(half_);
    for (int j = 0; j < half_; ++j) {
        const uint32_t index = reversed[j];
        out[2 * j] = workIm[index] * scale;
        out[2 * j + 1] = workRe[index] * scale;
    }
}

} // namespace neri::vocalsep
