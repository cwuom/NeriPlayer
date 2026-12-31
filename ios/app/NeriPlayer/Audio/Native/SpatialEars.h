#pragma once

#include <AudioToolbox/AudioToolbox.h>
#include <array>
#include <vector>

namespace neri::ios {

/// 把六个声道算成戴着耳机时两只耳朵听到的声音，用的是系统自带的空间混音器。
///
/// 不能把六个声道直接交给播放器：歌本身是双声道的，系统只会把它们压回左右两个，前后全没了
class SpatialEars {
public:
    static constexpr int kChannels = 6;

    /// 建不成时 `valid` 为假。`maxFrames` 是一次最多多少帧
    SpatialEars(double sampleRate, int maxFrames);
    ~SpatialEars();
    SpatialEars(const SpatialEars &) = delete;
    SpatialEars &operator=(const SpatialEars &) = delete;

    bool valid() const { return isReady_; }

    /// 这一段六个声道的声音写在这里，依次是左前、右前、中置、低音、左环绕、右环绕
    float *channel(int index) { return bed_[static_cast<size_t>(index)].data(); }

    /// 算好以后加到双声道交错的 `stereo` 上。音频线程用，不分配也不等锁
    void addTo(float *stereo, int frames);

private:
    static OSStatus feed(void *self, AudioUnitRenderActionFlags *, const AudioTimeStamp *, UInt32, UInt32 frames, AudioBufferList *list);

    AudioUnit mixer_ = nullptr;
    bool isReady_ = false;
    double played_ = 0;
    std::array<std::vector<float>, kChannels> bed_;
    std::array<std::vector<float>, 2> ears_;
};

} // namespace neri::ios
