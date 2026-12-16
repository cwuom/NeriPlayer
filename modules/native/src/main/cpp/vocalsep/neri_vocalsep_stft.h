#pragma once

#include "vocalsep/neri_vocalsep_fft.h"

#include <cstddef>
#include <vector>

namespace neri::vocalsep {

/** 人声分离模型约定的频谱布局，改动必须和训练侧同步 */
struct StftLayout {
    int fftSize = 4096;
    int hop = 1024;
    int bins = 2048;
    int frames = 256;
};

/** 归一化后的目标响度和不再继续放大的下限，与训练时一致 */
constexpr float kTargetRms = 0.1f;
constexpr float kRmsFloor = 1e-3f;
constexpr int kChannels = 2;
constexpr int kPlanes = 4;

/**
 * 一个推理窗口的前后处理：立体声 PCM 与模型输入输出频谱互转
 * 频谱按 [左实部, 右实部, 左虚部, 右虚部][频点][帧] 连续存放
 * 实例自带工作区，同一个实例不能被多个线程同时使用
 */
class WindowCodec {
public:
    explicit WindowCodec(const StftLayout& layout);

    bool valid() const { return valid_; }

    /** 一个窗口的采样帧数 */
    int windowFrames() const { return windowFrames_; }

    /** 频谱的 float 个数 */
    size_t spectrumSize() const { return spectrumSize_; }

    /** 整个窗口两个声道共用的响度归一化增益 */
    float loudnessGain(const float* stereo) const;

    /** stereo[windowFrames * 2] 乘以 gain 后做 STFT，写入 spectrum */
    void analyze(const float* stereo, float gain, float* spectrum);

    /** spectrum 做 iSTFT 后乘以 scale，写入 stereo[windowFrames * 2] */
    void synthesize(const float* spectrum, float scale, float* stereo);

private:
    void loadPadded(const float* stereo, int channel, float gain);

    StftLayout layout_;
    bool valid_ = false;
    int windowFrames_ = 0;
    size_t spectrumSize_ = 0;
    int rowStride_ = 0;
    RealFft fft_;
    std::vector<float> window_;
    std::vector<float> inverseEnvelope_;
    std::vector<float> padded_;
    std::vector<float> frame_;
    std::vector<float> blockRe_;
    std::vector<float> blockIm_;
};

} // namespace neri::vocalsep
