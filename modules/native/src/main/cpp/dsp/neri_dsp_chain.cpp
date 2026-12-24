#include "dsp/neri_dsp_chain.h"

#include <cstring>
#include <ctime>

namespace neri::dsp {
namespace {

constexpr double kSmoothingMs = 12.0;
constexpr double kMovingSeconds = 0.2;
constexpr double kFadeMs = 40.0;
// 刚接进来的环节先把送进去的声音渐入，不然回声里会留下开头那一下
constexpr double kWakeMs = 8.0;
constexpr float kMaxBoostPower = 15.85f; // 12 dB
constexpr float kReferenceFloor = 1.0e-6f;
constexpr float kLoudestPower = 1.0e30f;
constexpr double kReferenceDecayDbPerSecond = 3.0;
constexpr float kSafetyCeiling = 32767.0f / 32768.0f;
constexpr float kSafetyReleaseMs = 80.0f;
// 比 24 位的最低一位还小，直接当作无声，16 位的抖动也就不会在静音里响个不停
constexpr float kSilence = 1.0e-7f;

int framesIn(int sampleRate, double milliseconds) {
    return std::max(1, static_cast<int>(std::lround(sampleRate * milliseconds * 0.001)));
}

void fadeIn(const ChainBlock& block, int played, int length) {
    for (size_t channel = 0; channel < static_cast<size_t>(block.channels); ++channel) {
        for (int i = 0; i < std::min(block.frames, length - played); ++i) {
            block.data[channel][i] *= easeInOut(static_cast<float>(played + i) / static_cast<float>(length));
        }
    }
}

int64_t threadCpuNanos() {
    timespec now{};
    clock_gettime(CLOCK_THREAD_CPUTIME_ID, &now);
    return static_cast<int64_t>(now.tv_sec) * 1000000000 + now.tv_nsec;
}

float power(const ChainBlock& block) {
    float loudest = 0.0f;
    for (int channel = 0; channel < block.channels; ++channel) {
        const float* data = block.data[static_cast<size_t>(channel)];
        float sum = 0.0f;
        for (int i = 0; i < block.frames; ++i) {
            sum += data[i] * data[i];
        }
        loudest = std::max(loudest, std::min(sum, kLoudestPower));
    }
    return loudest / static_cast<float>(block.frames);
}

template <size_t N>
ChainBlock blockOf(std::array<std::array<float, kChainBlockFrames>, N>& planes, int channels, int frames, float smoothing) {
    ChainBlock block{{}, channels, frames, smoothing};
    for (size_t i = 0; i < static_cast<size_t>(channels); ++i) {
        block.data[i] = planes[i].data();
    }
    return block;
}

template <int Encoding, size_t N>
void decodePlanes(
    const uint8_t* input, std::array<std::array<float, kChainBlockFrames>, N>& planes, int channels, int frames, int sampleBytes
) {
    for (int i = 0; i < frames; ++i) {
        for (int channel = 0; channel < channels; ++channel) {
            planes[static_cast<size_t>(channel)][static_cast<size_t>(i)] = readPcmSample(Encoding, input);
            input += sampleBytes;
        }
    }
}

} // namespace

void LoudnessGuard::configure(double sampleRate) {
    sampleRate_ = sampleRate;
    limiter_.configure(sampleRate);
    limiter_.setParams(kSafetyCeiling, kSafetyReleaseMs, true);
    reset();
}

void LoudnessGuard::reset() {
    reference_ = 0.0f;
    level_ = 0.0f;
    gain_ = 1.0f;
    limiter_.reset();
}

void LoudnessGuard::listen(const ChainBlock& input) {
    const float now = power(input);
    if (now > reference_) {
        reference_ += (now - reference_) * timeCoefficient(sampleRate_ / input.frames, 20.0);
    } else {
        reference_ *= static_cast<float>(std::pow(10.0, -kReferenceDecayDbPerSecond * 0.1 * input.frames / sampleRate_));
    }
}

void LoudnessGuard::apply(const ChainBlock& output) {
    const double blockRate = sampleRate_ / output.frames;
    const float now = power(output);
    level_ += (now - level_) * timeCoefficient(blockRate, now > level_ ? 20.0 : 200.0);
    const float allowed = std::max(reference_, kReferenceFloor) * kMaxBoostPower;
    const float target = level_ > allowed ? std::sqrt(allowed / level_) : 1.0f;
    const float next = gain_ + (target - gain_) * timeCoefficient(blockRate, target < gain_ ? 5.0 : 300.0);
    const ParameterRamp ramp{gain_, next, (next - gain_) / static_cast<float>(output.frames), 0};
    gain_ = next > 0.9999f ? 1.0f : next;
    for (int channel = 0; channel < output.channels; ++channel) {
        applyGainRamp(output.data[static_cast<size_t>(channel)], output.frames, ramp);
    }
    limiter_.process(output);
}

ChainProgram::ChainProgram(int sampleRate, int channels)
    : sampleRate_(sampleRate), channels_(channels), wakeFrames_(framesIn(sampleRate, kWakeMs)) {}

std::unique_ptr<ChainProgram> ChainProgram::build(const float* layout, int nodeCount, int sampleRate, int channels) {
    if (layout == nullptr || nodeCount < 1 || nodeCount > kChainMaxNodes) return nullptr;
    if (sampleRate < 8000 || sampleRate > 768000 || channels < 1 || channels > kChainMaxChannels) return nullptr;
    const ChainFormat format{static_cast<double>(sampleRate), channels};
    size_t bytes = 0;
    for (int i = 0; i < nodeCount; ++i) {
        const float kind = layout[i * kChainNodeStride];
        if (!(kind >= 0.0f && kind < static_cast<float>(ChainNodeKind::Count))) return nullptr;
        bytes += chainNodeBytes(static_cast<ChainNodeKind>(static_cast<int>(kind)), format);
    }
    if (bytes > kChainMaxBytes) return nullptr;
    std::unique_ptr<ChainProgram> program(new ChainProgram(sampleRate, channels));
    program->slots_.reserve(static_cast<size_t>(nodeCount));
    for (int i = 0; i < nodeCount; ++i) {
        const float* entry = layout + i * kChainNodeStride;
        Slot slot{static_cast<ChainNodeKind>(static_cast<int>(entry[0])), nullptr, {}, false, program->wakeFrames_};
        slot.node = makeChainNode(slot.kind, format);
        apply(slot, entry, true);
        if (slot.node != nullptr) slot.node->reset();
        program->slots_.push_back(std::move(slot));
    }
    program->guard_.configure(format.sampleRate);
    return program;
}

void ChainProgram::apply(Slot& slot, const float* entry, bool snap) {
    const float mix = entry[1] > 0.5f && std::isfinite(entry[2]) ? clampf(entry[2], 0.0f, 1.0f) : 0.0f;
    slot.mix.set(mix, snap);
    if (slot.node == nullptr) return;
    ChainParams params;
    std::copy(entry + 3, entry + kChainNodeStride, params.begin());
    sanitizeChainParams(slot.kind, params);
    slot.node->setParams(params, snap || slot.resting);
}

bool ChainProgram::setParams(const float* layout, int nodeCount) {
    if (layout == nullptr || nodeCount != static_cast<int>(slots_.size())) return false;
    for (int i = 0; i < nodeCount; ++i) {
        if (layout[i * kChainNodeStride] != static_cast<float>(slots_[static_cast<size_t>(i)].kind)) return false;
    }
    for (int i = 0; i < nodeCount; ++i) {
        apply(slots_[static_cast<size_t>(i)], layout + i * kChainNodeStride, false);
    }
    moving_ = static_cast<int>(sampleRate_ * kMovingSeconds);
    return true;
}

void ChainProgram::reset() {
    for (auto& slot : slots_) {
        if (slot.node != nullptr) slot.node->reset();
    }
    guard_.reset();
}

void ChainProgram::run(Slot& slot, const ChainBlock& block) {
    if (slot.node == nullptr) return;
    const auto mix = slot.mix.ramp(block);
    if (mix.start == 0.0f && mix.end == 0.0f) {
        slot.resting = true;
        return;
    }
    if (slot.resting) {
        // 停了一阵子，里面还留着很久以前的声音
        slot.node->reset();
        slot.resting = false;
        slot.woken = 0;
    }
    if (mix.start == 1.0f && mix.end == 1.0f) {
        slot.node->process(block);
        return;
    }
    for (size_t channel = 0; channel < static_cast<size_t>(block.channels); ++channel) {
        std::copy(block.data[channel], block.data[channel] + block.frames, dry_[channel].begin());
    }
    if (slot.woken < wakeFrames_) {
        fadeIn(block, slot.woken, wakeFrames_);
        slot.woken += block.frames;
    }
    slot.node->process(block);
    for (size_t channel = 0; channel < static_cast<size_t>(block.channels); ++channel) {
        float* wet = block.data[channel];
        const float* dry = dry_[channel].data();
        for (int i = 0; i < block.frames; ++i) {
            wet[i] = dry[i] + mix.at(i) * (wet[i] - dry[i]);
        }
    }
}

void ChainProgram::process(const ChainBlock& block) {
    moving_ = std::max(0, moving_ - block.frames);
    guard_.listen(block);
    for (auto& slot : slots_) {
        run(slot, block);
    }
    guard_.apply(block);
}

bool ChainEngine::configure(int sampleRate, int channels, int encoding) {
    const int sampleBytes = bytesPerSample(encoding);
    if (sampleRate < 8000 || sampleRate > 768000 || channels < 1 || channels > kChainMaxChannels || sampleBytes == 0) {
        sampleRate_ = 0;
        current_.reset();
        previous_.reset();
        fading_ = false;
        return false;
    }
    // 无缝切歌会用同样的格式再配置一次，这时回声和混响接着往下走
    if (sampleRate != sampleRate_ || channels != channels_) {
        current_.reset();
        previous_.reset();
        fading_ = false;
    }
    sampleRate_ = sampleRate;
    channels_ = channels;
    encoding_ = encoding;
    bytesPerSample_ = sampleBytes;
    fadeFrames_ = framesIn(sampleRate, kFadeMs);
    wakeFrames_ = framesIn(sampleRate, kWakeMs);
    return true;
}

bool ChainEngine::install(std::unique_ptr<ChainProgram>& next, bool smooth) {
    if (!configured() || fading_ || retired_ != nullptr) return false;
    if (next != nullptr && !next->fits(sampleRate_, channels_)) return false;
    if (next == nullptr && current_ == nullptr) return true;
    previous_ = std::move(current_);
    current_ = std::move(next);
    fading_ = true;
    faded_ = 0;
    if (!smooth) finishFade();
    return true;
}

std::unique_ptr<ChainProgram> ChainEngine::takeRetired() {
    return std::move(retired_);
}

void ChainEngine::finishFade() {
    fading_ = false;
    retired_ = std::move(previous_);
}

bool ChainEngine::setParams(const float* layout, int nodeCount) {
    return current_ != nullptr && current_->setParams(layout, nodeCount);
}

void ChainEngine::reset() {
    if (fading_) finishFade();
    if (current_ != nullptr) current_->reset();
}

int ChainEngine::blockFrames(size_t available) const {
    int frames = current_ != nullptr ? current_->blockFrames() : kChainBlockFrames;
    if (previous_ != nullptr) frames = std::min(frames, previous_->blockFrames());
    return static_cast<int>(std::min(static_cast<size_t>(frames), available));
}

bool ChainEngine::runProgram(ChainProgram* program, Planes& planes, int frames) {
    for (size_t channel = 0; channel < static_cast<size_t>(channels_); ++channel) {
        std::copy(dry_[channel].begin(), dry_[channel].begin() + frames, planes[channel].begin());
    }
    if (program == nullptr) return true;
    const float smoothing = timeCoefficient(static_cast<double>(sampleRate_) / frames, kSmoothingMs);
    const ChainBlock block = blockOf(planes, channels_, frames, smoothing);
    if (fading_ && program == current_.get()) fadeIn(block, std::min(faded_, wakeFrames_), wakeFrames_);
    program->process(block);
    // 任何一个样本不是正常的数，加起来就不是
    float sum = 0.0f;
    for (size_t channel = 0; channel < static_cast<size_t>(channels_); ++channel) {
        for (int i = 0; i < frames; ++i) {
            sum += block.data[channel][i] * 0.0f;
        }
    }
    if (sum == 0.0f) return true;
    program->reset();
    for (size_t channel = 0; channel < static_cast<size_t>(channels_); ++channel) {
        std::copy(dry_[channel].begin(), dry_[channel].begin() + frames, planes[channel].begin());
    }
    return false;
}

void ChainEngine::crossfade(int frames) {
    const float step = 1.0f / static_cast<float>(fadeFrames_);
    for (size_t channel = 0; channel < static_cast<size_t>(channels_); ++channel) {
        for (int i = 0; i < frames; ++i) {
            const auto index = static_cast<size_t>(i);
            const float amount = easeInOut(std::min(1.0f, static_cast<float>(faded_ + i + 1) * step));
            wet_[channel][index] = old_[channel][index] + amount * (wet_[channel][index] - old_[channel][index]);
        }
    }
    faded_ += frames;
}

void ChainEngine::encode(uint8_t* output, int frames) {
    for (size_t i = 0; i < static_cast<size_t>(frames); ++i) {
        for (size_t channel = 0; channel < static_cast<size_t>(channels_); ++channel) {
            const float value = wet_[channel][i];
            if (std::fabs(value) < kSilence) {
                writePcmSample(encoding_, output, 0.0f);
            } else if (encoding_ == kEncodingPcm16) {
                writePcm16(output, value * 32768.0f + dither_.next());
            } else {
                writePcmSample(encoding_, output, value);
            }
            output += bytesPerSample_;
        }
    }
}

bool ChainEngine::renderBlock(const uint8_t* input, uint8_t* output, int frames) {
    switch (encoding_) {
        case kEncodingPcm16:
            decodePlanes<kEncodingPcm16>(input, dry_, channels_, frames, bytesPerSample_);
            break;
        case kEncodingPcm24:
            decodePlanes<kEncodingPcm24>(input, dry_, channels_, frames, bytesPerSample_);
            break;
        case kEncodingPcm32:
            decodePlanes<kEncodingPcm32>(input, dry_, channels_, frames, bytesPerSample_);
            break;
        default:
            decodePlanes<kEncodingPcmFloat>(input, dry_, channels_, frames, bytesPerSample_);
            break;
    }
    bool healthy = runProgram(current_.get(), wet_, frames);
    if (fading_) {
        healthy = runProgram(previous_.get(), old_, frames) && healthy;
        crossfade(frames);
        if (faded_ >= fadeFrames_) finishFade();
    }
    encode(output, frames);
    return healthy;
}

int ChainEngine::process(const uint8_t* input, uint8_t* output, size_t bytes) {
    if (!configured() || input == nullptr || output == nullptr) return -1;
    const size_t stride = static_cast<size_t>(frameBytes());
    if (bytes % stride != 0) return -1;
    size_t offset = 0;
    int status = kStatusProcessed;
    if (!idle()) {
        const ScopedDenormalFlush denormalFlush;
        const int64_t started = threadCpuNanos();
        while (offset < bytes && !idle()) {
            const int frames = blockFrames((bytes - offset) / stride);
            if (!renderBlock(input + offset, output + offset, frames)) {
                stats_.recoveries += 1;
                status |= kStatusRecovered;
            }
            offset += static_cast<size_t>(frames) * stride;
            stats_.processedFrames += frames;
        }
        stats_.cpuNanos += threadCpuNanos() - started;
    }
    // 没有链，或者这一段里刚好淡完：剩下的逐字节照抄
    if (offset < bytes && output != input) std::memmove(output + offset, input + offset, bytes - offset);
    if (idle()) status |= kStatusIdle;
    if (fading_) status |= kStatusFading;
    if (retired_ != nullptr) status |= kStatusRetired;
    return status;
}

ChainStats ChainEngine::takeStats() {
    ChainStats result = stats_;
    stats_ = ChainStats{};
    if (current_ != nullptr) result.limiterReductionDb = -gainToDb(current_->takeMinGain());
    return result;
}

} // namespace neri::dsp
