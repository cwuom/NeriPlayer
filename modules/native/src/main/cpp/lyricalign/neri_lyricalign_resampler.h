#pragma once

#include <cstdint>
#include <vector>

namespace neri::lyricalign {

constexpr int kSampleRate = 16000;

/** 把任意采样率的单声道音频边收边转成 16 kHz，分多少次送进来结果都一样 */
class Resampler {
public:
    /** 采样率不在 8 kHz 到 768 kHz 之间时 valid() 为 false */
    explicit Resampler(int sourceRate);

    bool valid() const { return up_ > 0; }

    /** 转好的样本接在 out 后面 */
    void push(const float* input, int count, std::vector<float>& out);

    /** 输入结束，取出还留在滤波器里的尾巴 */
    void flush(std::vector<float>& out);

private:
    void drain(std::vector<float>& out, int64_t limit);

    int up_ = 0;
    int down_ = 0;
    int phases_ = 0;
    int taps_ = 0;
    std::vector<float> table_;
    std::vector<float> pending_;
    /** pending_ 第一个样本在整段输入里的位置，开头垫的静音算负数 */
    int64_t base_ = 0;
    int64_t received_ = 0;
    int64_t produced_ = 0;
};

} // namespace neri::lyricalign
