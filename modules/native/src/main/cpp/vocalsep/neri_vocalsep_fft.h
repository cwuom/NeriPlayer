#pragma once

#include <array>
#include <cstdint>
#include <vector>

namespace neri::vocalsep {

/**
 * 长度为 2^k 或 35 * 2^k 的实数 FFT，内部用一半长度的复数 FFT 实现
 * 35 / 32 与 48 / 44.1 只差 0.5%：48 kHz 的音频用 35 * 2^k 点变换，频点间隔就和 44.1 kHz 的 2^k 点对得上
 * 实例自带工作区，同一个实例不能被多个线程同时使用
 */
class RealFft {
public:
    /** size 必须是不小于 16 的 2^k 或不小于 280 的 35 * 2^k，否则 valid() 为 false */
    explicit RealFft(int size);

    bool valid() const { return valid_; }
    int size() const { return size_; }

    /** in[size] -> re/im[size / 2 + 1]，不做归一化 */
    void forward(const float* in, float* re, float* im);

    /** re/im[size / 2 + 1] -> out[size]，结果带 1 / size */
    void inverse(const float* re, const float* im, float* out);

private:
    void transform();

    template <int Radix>
    void oddStage(int len, const float* cosTable, const float* sinTable);

    int size_ = 0;
    int half_ = 0;
    bool valid_ = false;
    /** 先做 5 点和 7 点蝶形把长度降到 2 的幂；本来就是 2 的幂时两者都是 1 */
    std::array<int, 2> oddRadix_{1, 1};
    int binaryLen_ = 0;
    std::vector<float> oddCos_;
    std::vector<float> oddSin_;
    std::vector<float> stageCos_;
    std::vector<float> stageSin_;
    std::vector<float> postCos_;
    std::vector<float> postSin_;
    std::vector<uint32_t> reversed_;
    std::vector<float> workRe_;
    std::vector<float> workIm_;
};

} // namespace neri::vocalsep
