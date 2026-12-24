#include "PitchShifter.h"

#include <algorithm>
#include <cstring>

namespace neri::ios {

PitchShifter::~PitchShifter() { close(); }

void PitchShifter::close() {
    if (unit_ == nullptr) return;
    AudioUnitUninitialize(unit_);
    AudioComponentInstanceDispose(unit_);
    unit_ = nullptr;
}

bool PitchShifter::prepare(double sampleRate, int maxFrames) {
    close();
    AudioComponentDescription wanted{kAudioUnitType_FormatConverter, kAudioUnitSubType_NewTimePitch, kAudioUnitManufacturer_Apple, 0, 0};
    AudioComponent component = AudioComponentFindNext(nullptr, &wanted);
    if (component == nullptr || AudioComponentInstanceNew(component, &unit_) != noErr) {
        unit_ = nullptr;
        return false;
    }
    AudioStreamBasicDescription format{};
    format.mSampleRate = sampleRate;
    format.mFormatID = kAudioFormatLinearPCM;
    format.mFormatFlags = static_cast<AudioFormatFlags>(kAudioFormatFlagsNativeFloatPacked) | kAudioFormatFlagIsNonInterleaved;
    format.mBytesPerPacket = format.mBytesPerFrame = sizeof(float);
    format.mFramesPerPacket = 1;
    format.mChannelsPerFrame = 2;
    format.mBitsPerChannel = 32;
    const auto frames = static_cast<UInt32>(maxFrames);
    AURenderCallbackStruct source{&PitchShifter::pull, this};
    OSStatus status = AudioUnitSetProperty(unit_, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Input, 0, &format, sizeof(format));
    if (status == noErr) status = AudioUnitSetProperty(unit_, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Output, 0, &format, sizeof(format));
    if (status == noErr) status = AudioUnitSetProperty(unit_, kAudioUnitProperty_MaximumFramesPerSlice, kAudioUnitScope_Global, 0, &frames, sizeof(frames));
    if (status == noErr) status = AudioUnitSetProperty(unit_, kAudioUnitProperty_SetRenderCallback, kAudioUnitScope_Input, 0, &source, sizeof(source));
    if (status == noErr) status = AudioUnitInitialize(unit_);
    if (status != noErr) {
        close();
        return false;
    }
    for (auto &channel : ring_) channel.assign(static_cast<size_t>(maxFrames) * 2, 0.0f);
    reset();
    return true;
}

void PitchShifter::setSemitones(float value) {
    if (unit_ != nullptr) AudioUnitSetParameter(unit_, kNewTimePitchParam_Pitch, kAudioUnitScope_Global, 0, value * 100, 0);
}

void PitchShifter::reset() {
    if (unit_ == nullptr) return;
    AudioUnitReset(unit_, kAudioUnitScope_Global, 0);
    for (auto &channel : ring_) std::fill(channel.begin(), channel.end(), 0.0f);
    head_ = 0;
    count_ = 0;
    time_ = 0;
}

void PitchShifter::push(const float *left, const float *right, int frames) {
    const size_t capacity = ring_[0].size();
    for (int i = 0; i < frames; ++i) {
        const size_t slot = (head_ + count_) % capacity;
        ring_[0][slot] = left[i];
        ring_[1][slot] = right[i];
        if (count_ < capacity) ++count_; else head_ = (head_ + 1) % capacity;
    }
}

OSStatus PitchShifter::pull(void *context, AudioUnitRenderActionFlags *, const AudioTimeStamp *, UInt32, UInt32 frames, AudioBufferList *data) {
    auto &self = *static_cast<PitchShifter *>(context);
    const size_t capacity = self.ring_[0].size();
    const size_t ready = std::min<size_t>(frames, self.count_);
    if (ready < frames) ++self.underruns_;
    for (UInt32 channel = 0; channel < data->mNumberBuffers && channel < 2; ++channel) {
        auto *output = static_cast<float *>(data->mBuffers[channel].mData);
        for (size_t i = 0; i < ready; ++i) output[i] = self.ring_[channel][(self.head_ + i) % capacity];
        std::memset(output + ready, 0, (frames - ready) * sizeof(float));
    }
    self.head_ = (self.head_ + ready) % capacity;
    self.count_ -= ready;
    return noErr;
}

void PitchShifter::process(float *left, float *right, int frames) {
    push(left, right, frames);
    struct { AudioBufferList list; AudioBuffer second; } output{};
    output.list.mNumberBuffers = 2;
    const auto bytes = static_cast<UInt32>(static_cast<size_t>(frames) * sizeof(float));
    output.list.mBuffers[0] = {1, bytes, left};
    output.list.mBuffers[1] = {1, bytes, right};
    AudioTimeStamp stamp{};
    stamp.mSampleTime = time_;
    stamp.mFlags = kAudioTimeStampSampleTimeValid;
    AudioUnitRenderActionFlags flags = 0;
    if (AudioUnitRender(unit_, &flags, &stamp, 0, static_cast<UInt32>(frames), &output.list) != noErr) {
        std::memset(left, 0, bytes);
        std::memset(right, 0, bytes);
    }
    time_ += frames;
}

} // namespace neri::ios
