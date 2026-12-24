#pragma once

#include <AudioToolbox/AudioToolbox.h>

#include <vector>

namespace neri::ios {

/// 不改变速度的升降调，用系统自带的 NewTimePitch。
/// 它自己先攒约 90 毫秒才出声，之后每次进多少出多少；中间的环形缓冲只防它偶尔多要几帧
class PitchShifter {
public:
    ~PitchShifter();
    bool prepare(double sampleRate, int maxFrames);
    void setSemitones(float value);
    void reset();
    void process(float *left, float *right, int frames);
    bool isReady() const { return unit_ != nullptr; }
    long underruns() const { return underruns_; }

private:
    static OSStatus pull(void *context, AudioUnitRenderActionFlags *, const AudioTimeStamp *, UInt32, UInt32 frames, AudioBufferList *data);
    void push(const float *left, const float *right, int frames);
    void close();

    AudioUnit unit_ = nullptr;
    std::vector<float> ring_[2];
    size_t head_ = 0, count_ = 0;
    double time_ = 0;
    long underruns_ = 0;
};

} // namespace neri::ios
