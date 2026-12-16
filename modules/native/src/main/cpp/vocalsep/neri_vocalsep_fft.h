#pragma once

#include <cstdint>
#include <vector>

namespace neri::vocalsep {

/**
 * 长度为 2 的幂的实数 FFT，内部用一半长度的复数 FFT 实现
 * 实例自带工作区，同一个实例不能被多个线程同时使用
 */
class RealFft {
public:
    /** size 必须是不小于 16 的 2 的幂，否则 valid() 为 false */
    explicit RealFft(int size);

    bool valid() const { return valid_; }
    int size() const { return size_; }

    /** in[size] -> re/im[size / 2 + 1]，不做归一化 */
    void forward(const float* in, float* re, float* im);

    /** re/im[size / 2 + 1] -> out[size]，结果带 1 / size */
    void inverse(const float* re, const float* im, float* out);

private:
    void transform();

    int size_ = 0;
    int half_ = 0;
    bool valid_ = false;
    std::vector<float> stageCos_;
    std::vector<float> stageSin_;
    std::vector<float> postCos_;
    std::vector<float> postSin_;
    std::vector<uint32_t> reversed_;
    std::vector<float> workRe_;
    std::vector<float> workIm_;
};

} // namespace neri::vocalsep
