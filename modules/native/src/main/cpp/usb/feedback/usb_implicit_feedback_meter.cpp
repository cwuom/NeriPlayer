#include "usb/feedback/usb_implicit_feedback_meter.h"

namespace neri::usb::feedback {
namespace {

constexpr uint32_t kWarmupMs = 64;

} // namespace

bool ImplicitFeedbackMeter::configure(
    const ImplicitFeedbackMeterConfig& config,
    FeedbackRateQ32 nominalRateQ32
) {
    configured_ = false;
    reset();
    if (config.busUnitsPerSecond == 0 ||
        config.captureIntervalUnits == 0 || config.captureIntervalUnits > kMaximumImplicitFeedbackIntervalUnits ||
        config.playbackIntervalUnits == 0 ||
        config.playbackIntervalUnits > kMaximumImplicitFeedbackIntervalUnits ||
        nominalRateQ32 == 0 || nominalRateQ32 > kMaxSupportedRateQ32) {
        return false;
    }
    config_ = config;
    nominalRateQ32_ = nominalRateQ32;
    configured_ = true;
    return true;
}

void ImplicitFeedbackMeter::reset() {
    forgetWindow();
    unsettledBusUnits_ = 0;
}

void ImplicitFeedbackMeter::forgetWindow() {
    windowNext_ = 0;
    windowSize_ = 0;
    windowFrames_ = 0;
    windowBusUnits_ = 0;
}

void ImplicitFeedbackMeter::onPacketScheduled() {
    unsettledBusUnits_ += config_.playbackIntervalUnits;
}

uint64_t ImplicitFeedbackMeter::spanQ32(FeedbackRateQ32 rateQ32, uint64_t busUnits) const {
    return rateQ32 * busUnits / config_.playbackIntervalUnits;
}

ImplicitFeedbackObservation ImplicitFeedbackMeter::observe(const FeedbackCaptureCount& count) {
    if (!configured_) {
        return ImplicitFeedbackObservation::Empty;
    }
    onBatchElapsed(count);
    if (count.measuredPackets == 0 || count.frames == 0) {
        return ImplicitFeedbackObservation::Empty;
    }
    const uint32_t busUnits = count.measuredPackets * config_.captureIntervalUnits;
    const uint64_t expectedFrames = spanQ32(nominalRateQ32_, busUnits) >> 32U;
    // 单批允许一两个包的突发，时钟是否可用由后面的速率估计器判断
    const uint64_t tolerance = expectedFrames / 4U + 2U;
    if (count.frames > expectedFrames + tolerance || count.frames + tolerance < expectedFrames) {
        return ImplicitFeedbackObservation::Implausible;
    }
    pushBatch(Batch { static_cast<uint32_t>(count.frames), busUnits });
    const uint64_t warmupUnits = static_cast<uint64_t>(config_.busUnitsPerSecond) * kWarmupMs / 1000U;
    return windowBusUnits_ < warmupUnits
        ? ImplicitFeedbackObservation::Warming
        : ImplicitFeedbackObservation::Ready;
}

// 无法计数的包同样占用播放时长，这段时间就按当前速率发送
void ImplicitFeedbackMeter::onBatchElapsed(const FeedbackCaptureCount& count) {
    unsettledBusUnits_ -= (static_cast<int64_t>(count.measuredPackets) + count.lostPackets) *
        config_.captureIntervalUnits;
}

void ImplicitFeedbackMeter::pushBatch(const Batch& batch) {
    if (windowSize_ == kWindowBatches) {
        windowFrames_ -= window_[windowNext_].frames;
        windowBusUnits_ -= window_[windowNext_].busUnits;
    } else {
        ++windowSize_;
    }
    window_[windowNext_] = batch;
    windowNext_ = (windowNext_ + 1U) % kWindowBatches;
    windowFrames_ += batch.frames;
    windowBusUnits_ += batch.busUnits;
}

FeedbackRateQ32 ImplicitFeedbackMeter::rateQ32() const {
    if (windowBusUnits_ == 0) {
        return 0;
    }
    return (windowFrames_ << 32U) * config_.playbackIntervalUnits / windowBusUnits_;
}

int64_t ImplicitFeedbackMeter::correctionQ32(
    const FeedbackCaptureCount& count,
    FeedbackRateQ32 previousRateQ32,
    FeedbackRateQ32 currentRateQ32
) const {
    if (!configured_) {
        return 0;
    }
    const uint64_t measuredUnits =
        static_cast<uint64_t>(count.measuredPackets) * config_.captureIntervalUnits;
    const int64_t rateChange =
        static_cast<int64_t>(currentRateQ32) - static_cast<int64_t>(previousRateQ32);
    return static_cast<int64_t>(count.frames << 32U) -
        static_cast<int64_t>(spanQ32(previousRateQ32, measuredUnits)) +
        rateChange * unsettledBusUnits_ / static_cast<int64_t>(config_.playbackIntervalUnits);
}

} // namespace neri::usb::feedback
