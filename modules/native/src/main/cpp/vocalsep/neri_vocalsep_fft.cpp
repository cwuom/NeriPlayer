#include "vocalsep/neri_vocalsep_fft.h"

#include <cmath>

namespace neri::vocalsep {

namespace {

constexpr double kTwoPi = 6.283185307179586476925286766559;
constexpr int kMinSize = 16;
constexpr int kOddFactor = 35;

bool isPowerOfTwo(int value) {
    return value > 0 && (value & (value - 1)) == 0;
}

template <int Radix>
struct OddTwiddles {
    static constexpr int kPairs = Radix / 2;
    float cosine[kPairs][kPairs];
    float sine[kPairs][kPairs];

    OddTwiddles() {
        for (int q = 0; q < kPairs; ++q) {
            for (int p = 0; p < kPairs; ++p) {
                const double angle = kTwoPi * ((q + 1) * (p + 1) % Radix) / Radix;
                cosine[q][p] = static_cast<float>(std::cos(angle));
                sine[q][p] = static_cast<float>(std::sin(angle));
            }
        }
    }
};

} // namespace

RealFft::RealFft(int size) {
    const bool mixed = size > 0 && size % kOddFactor == 0;
    if (!isPowerOfTwo(mixed ? size / kOddFactor : size) || size < kMinSize || (mixed && size < kOddFactor * 8)) {
        return;
    }
    size_ = size;
    half_ = size / 2;
    valid_ = true;
    if (mixed) {
        oddRadix_ = {5, 7};
    }

    // 奇数蝶形每一级的旋转因子按输出序号分段存放，第 0 段恒为 1，不存
    binaryLen_ = half_;
    for (const int radix : oddRadix_) {
        const int step = binaryLen_ / radix;
        for (int q = 1; q < radix; ++q) {
            for (int n = 0; n < step; ++n) {
                const double angle = kTwoPi * q * n / binaryLen_;
                oddCos_.push_back(static_cast<float>(std::cos(angle)));
                oddSin_.push_back(static_cast<float>(-std::sin(angle)));
            }
        }
        binaryLen_ = step;
    }

    // 每一级蝶形的旋转因子连续存放，内层循环才能被向量化
    stageCos_.reserve(static_cast<size_t>(half_));
    stageSin_.reserve(static_cast<size_t>(half_));
    for (int len = binaryLen_; len >= 8; len >>= 1) {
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
    while ((1 << bits) < binaryLen_) {
        ++bits;
    }
    reversed_.resize(static_cast<size_t>(half_));
    for (int k = 0; k < half_; ++k) {
        uint32_t value = 0;
        int rest = k;
        int block = half_;
        for (const int radix : oddRadix_) {
            block /= radix;
            value += static_cast<uint32_t>(rest % radix * block);
            rest /= radix;
        }
        for (int bit = 0; bit < bits; ++bit) {
            if ((rest >> bit) & 1) {
                value += 1u << (bits - 1 - bit);
            }
        }
        reversed_[static_cast<size_t>(k)] = value;
    }

    workRe_.resize(static_cast<size_t>(half_));
    workIm_.resize(static_cast<size_t>(half_));
}

// 频域抽取的奇数点蝶形：把每段 len 个点拆成 Radix 段，第 q 段存放序号除以 Radix 余 q 的频点
template <int Radix>
void RealFft::oddStage(int len, const float* cosTable, const float* sinTable) {
    constexpr int kPairs = Radix / 2;
    static const OddTwiddles<Radix> table;
    const int step = len / Radix;
    for (int base = 0; base < half_; base += len) {
        float* __restrict re = workRe_.data() + base;
        float* __restrict im = workIm_.data() + base;
        for (int n = 0; n < step; ++n) {
            const float firstRe = re[n];
            const float firstIm = im[n];
            float sumRe[kPairs];
            float sumIm[kPairs];
            float diffRe[kPairs];
            float diffIm[kPairs];
            float totalRe = firstRe;
            float totalIm = firstIm;
            for (int p = 0; p < kPairs; ++p) {
                const int near = n + (p + 1) * step;
                const int far = n + (Radix - 1 - p) * step;
                sumRe[p] = re[near] + re[far];
                sumIm[p] = im[near] + im[far];
                diffRe[p] = re[near] - re[far];
                diffIm[p] = im[near] - im[far];
                totalRe += sumRe[p];
                totalIm += sumIm[p];
            }
            re[n] = totalRe;
            im[n] = totalIm;
            for (int q = 0; q < kPairs; ++q) {
                float evenRe = firstRe;
                float evenIm = firstIm;
                float oddRe = 0.0f;
                float oddIm = 0.0f;
                for (int p = 0; p < kPairs; ++p) {
                    evenRe += table.cosine[q][p] * sumRe[p];
                    evenIm += table.cosine[q][p] * sumIm[p];
                    oddRe += table.sine[q][p] * diffIm[p];
                    oddIm += table.sine[q][p] * diffRe[p];
                }
                const int low = q * step + n;
                const int high = (Radix - 2 - q) * step + n;
                const float lowRe = evenRe + oddRe;
                const float lowIm = evenIm - oddIm;
                const float highRe = evenRe - oddRe;
                const float highIm = evenIm + oddIm;
                re[low + step] = lowRe * cosTable[low] - lowIm * sinTable[low];
                im[low + step] = lowRe * sinTable[low] + lowIm * cosTable[low];
                re[high + step] = highRe * cosTable[high] - highIm * sinTable[high];
                im[high + step] = highRe * sinTable[high] + highIm * cosTable[high];
            }
        }
    }
}

// 频域抽取的基 2 蝶形，输出是位反转序，由调用方按 reversed_ 取数
void RealFft::transform() {
    if (binaryLen_ != half_) {
        const int second = half_ / 5;
        const size_t secondTable = static_cast<size_t>(half_ - second);
        oddStage<5>(half_, oddCos_.data(), oddSin_.data());
        oddStage<7>(second, oddCos_.data() + secondTable, oddSin_.data() + secondTable);
    }
    float* __restrict re = workRe_.data();
    float* __restrict im = workIm_.data();
    const float* cosTable = stageCos_.data();
    const float* sinTable = stageSin_.data();
    for (int len = binaryLen_; len >= 8; len >>= 1) {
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
