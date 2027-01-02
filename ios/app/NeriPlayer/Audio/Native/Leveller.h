#pragma once

#include "NeriSound.h"

#include <vector>

namespace neri::ios {

/// 逐曲音量均衡，算法和常数同安卓的 VolumeNormalizer：累计响度得出目标增益，再用限幅包络兜住峰值
class Leveller {
public:
    void prepare(double sampleRate, int maxFrames, NeriLoudness prior);
    void process(float *interleaved, int frames);
    /// 最大提升和音源补偿放着歌也能改，只影响之后的目标，不清掉已经量到的
    void tune(float sourceGain, float maxGain);
    /// 直接落到目标值
    void settle() { gain_ = limiterGain_ = targetGain(); }
    NeriLoudness measured() const;
    /// 上一次 process 给每一帧乘了多少
    const float *gains() const { return envelope_.data(); }

private:
    float targetGain() const;
    float peakSafeGain(float peak) const;

    double sampleRate_ = 48000;
    float gain_ = 1, limiterGain_ = 1;
    float sourceGain_ = 1, maxGain_ = 1.9952623f;
    /// 含以前的测量，用来求目标增益
    double sum_ = 0, samples_ = 0;
    float peak_ = 0;
    /// 只含这次放的，写回去时不能把以前的再算一遍
    double freshSum_ = 0, freshSamples_ = 0, freshSeconds_ = 0;
    float freshPeak_ = 0;
    std::vector<float> envelope_;
};

} // namespace neri::ios
