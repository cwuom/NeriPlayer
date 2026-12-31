#include "SpatialEars.h"

#include <algorithm>
#include <cstddef>

namespace neri::ios {

namespace {

/// 摆法里补的音色是按中置平均 0 dB 算的，混音器实际低 0.23 dB
constexpr float kLevel = 1.027f;

template <typename Value> bool set(AudioUnit unit, AudioUnitPropertyID property, AudioUnitScope scope, const Value &value) {
    return AudioUnitSetProperty(unit, property, scope, 0, &value, sizeof(value)) == noErr;
}

AudioStreamBasicDescription format(double sampleRate, UInt32 channels) {
    AudioStreamBasicDescription format{};
    format.mSampleRate = sampleRate;
    format.mFormatID = kAudioFormatLinearPCM;
    format.mFormatFlags = static_cast<AudioFormatFlags>(kAudioFormatFlagsNativeFloatPacked) | static_cast<AudioFormatFlags>(kAudioFormatFlagIsNonInterleaved);
    format.mBytesPerPacket = format.mBytesPerFrame = sizeof(float);
    format.mFramesPerPacket = 1;
    format.mChannelsPerFrame = channels;
    format.mBitsPerChannel = 32;
    return format;
}

} // namespace

SpatialEars::SpatialEars(double sampleRate, int maxFrames) {
    for (auto &channel : bed_) channel.assign(static_cast<size_t>(maxFrames), 0.0f);
    for (auto &ear : ears_) ear.assign(static_cast<size_t>(maxFrames), 0.0f);
    const AudioComponentDescription wanted{kAudioUnitType_Mixer, kAudioUnitSubType_SpatialMixer, kAudioUnitManufacturer_Apple, 0, 0};
    AudioComponent component = AudioComponentFindNext(nullptr, &wanted);
    if (!component || AudioComponentInstanceNew(component, &mixer_) != noErr) return;
    AudioChannelLayout layout{};
    layout.mChannelLayoutTag = kAudioChannelLayoutTag_MPEG_5_1_A;
    const AURenderCallbackStruct source{feed, this};
    isReady_ = set(mixer_, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Input, format(sampleRate, kChannels)) &&
        set(mixer_, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Output, format(sampleRate, 2)) &&
        set(mixer_, kAudioUnitProperty_AudioChannelLayout, kAudioUnitScope_Input, layout) &&
        set(mixer_, kAudioUnitProperty_SpatialMixerOutputType, kAudioUnitScope_Global, UInt32{kSpatialMixerOutputType_Headphones}) &&
        set(mixer_, kAudioUnitProperty_SpatializationAlgorithm, kAudioUnitScope_Input, UInt32{kSpatializationAlgorithm_UseOutputType}) &&
        set(mixer_, kAudioUnitProperty_SpatialMixerSourceMode, kAudioUnitScope_Input, UInt32{kSpatialMixerSourceMode_AmbienceBed}) &&
        // 房间的回声会让歌变糊
        set(mixer_, kAudioUnitProperty_UsesInternalReverb, kAudioUnitScope_Global, UInt32{0}) &&
        set(mixer_, kAudioUnitProperty_MaximumFramesPerSlice, kAudioUnitScope_Global, static_cast<UInt32>(maxFrames)) &&
        set(mixer_, kAudioUnitProperty_SetRenderCallback, kAudioUnitScope_Input, source) && AudioUnitInitialize(mixer_) == noErr;
}

SpatialEars::~SpatialEars() {
    if (!mixer_) return;
    AudioUnitUninitialize(mixer_);
    AudioComponentInstanceDispose(mixer_);
}

OSStatus SpatialEars::feed(void *self, AudioUnitRenderActionFlags *, const AudioTimeStamp *, UInt32, UInt32 frames, AudioBufferList *list) {
    auto &ears = *static_cast<SpatialEars *>(self);
    for (UInt32 index = 0; index < list->mNumberBuffers; ++index) {
        AudioBuffer &buffer = list->mBuffers[index];
        const auto &samples = ears.bed_[std::min<size_t>(index, kChannels - 1)];
        std::copy_n(samples.data(), std::min<size_t>(frames, samples.size()), static_cast<float *>(buffer.mData));
    }
    return noErr;
}

void SpatialEars::addTo(float *stereo, int frames) {
    struct {
        AudioBufferList list;
        AudioBuffer second;
    } output{};
    static_assert(offsetof(decltype(output), second) == offsetof(AudioBufferList, mBuffers) + sizeof(AudioBuffer), "the two buffers have to follow each other");
    output.list.mNumberBuffers = 2;
    const auto bytes = static_cast<UInt32>(static_cast<size_t>(frames) * sizeof(float));
    output.list.mBuffers[0] = {1, bytes, ears_[0].data()};
    output.second = {1, bytes, ears_[1].data()};
    AudioTimeStamp time{};
    time.mFlags = kAudioTimeStampSampleTimeValid;
    time.mSampleTime = played_;
    played_ += frames;
    AudioUnitRenderActionFlags flags = 0;
    if (AudioUnitRender(mixer_, &flags, &time, 0, static_cast<UInt32>(frames), &output.list) != noErr) return;
    const auto *left = static_cast<const float *>(output.list.mBuffers[0].mData), *right = static_cast<const float *>(output.second.mData);
    for (int i = 0; i < frames; ++i) {
        stereo[2 * i] += kLevel * left[i];
        stereo[2 * i + 1] += kLevel * right[i];
    }
}

} // namespace neri::ios
