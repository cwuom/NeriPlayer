#include "usb/feedback/usb_implicit_feedback_meter.h"

#include <cassert>
#include <cstdint>

namespace {

using namespace neri::usb::feedback;

constexpr FeedbackRateQ32 kSixFrames = UINT64_C(6) << 32U;

ImplicitFeedbackMeter highSpeedMeter() {
    ImplicitFeedbackMeter meter;
    assert(meter.configure({ 8'000, 1, 1 }, kSixFrames));
    return meter;
}

void rejectsUnusableConfiguration() {
    ImplicitFeedbackMeter meter;
    assert(!meter.configure({ 0, 1, 1 }, kSixFrames));
    assert(!meter.configure({ 8'000, 0, 1 }, kSixFrames));
    assert(!meter.configure({ 8'000, 16, 1 }, kSixFrames));
    assert(!meter.configure({ 8'000, 1, 16 }, kSixFrames));
    assert(!meter.configure({ 8'000, 1, 1 }, 0));
    assert(meter.observe({ 192, 32, 0 }) == ImplicitFeedbackObservation::Empty);
    assert(meter.correctionQ32({ 192, 32, 0 }, kSixFrames, kSixFrames) == 0);
}

void waitsForEnoughHistoryBeforeReportingARate() {
    ImplicitFeedbackMeter meter = highSpeedMeter();
    assert(meter.rateQ32() == 0);
    assert(meter.observe({ 0, 32, 0 }) == ImplicitFeedbackObservation::Empty);
    assert(meter.observe({ 0, 0, 32 }) == ImplicitFeedbackObservation::Empty);
    for (int batch = 0; batch < 15; ++batch) {
        assert(meter.observe({ 192, 32, 0 }) == ImplicitFeedbackObservation::Warming);
    }
    assert(meter.observe({ 192, 32, 0 }) == ImplicitFeedbackObservation::Ready);
    assert(meter.rateQ32() == kSixFrames);
    meter.reset();
    assert(meter.observe({ 192, 32, 0 }) == ImplicitFeedbackObservation::Warming);
}

void ignoresBatchesThatCannotBeAClock() {
    ImplicitFeedbackMeter meter = highSpeedMeter();
    assert(meter.observe({ 192, 32, 0 }) == ImplicitFeedbackObservation::Warming);
    assert(meter.observe({ 64, 32, 0 }) == ImplicitFeedbackObservation::Implausible);
    assert(meter.observe({ 384, 32, 0 }) == ImplicitFeedbackObservation::Implausible);
    assert(meter.rateQ32() == kSixFrames);
}

void measuresOnlyPacketsWithKnownLength() {
    ImplicitFeedbackMeter meter = highSpeedMeter();
    assert(meter.observe({ 96, 16, 16 }) == ImplicitFeedbackObservation::Warming);
    assert(meter.rateQ32() == kSixFrames);
    assert(meter.correctionQ32({ 96, 16, 16 }, kSixFrames, kSixFrames) == 0);
}

void convertsBetweenServiceIntervals() {
    ImplicitFeedbackMeter slowCapture;
    assert(slowCapture.configure({ 8'000, 8, 1 }, kSixFrames));
    assert(slowCapture.observe({ 48, 1, 0 }) == ImplicitFeedbackObservation::Warming);
    assert(slowCapture.rateQ32() == kSixFrames);

    ImplicitFeedbackMeter slowPlayback;
    assert(slowPlayback.configure({ 8'000, 1, 8 }, kSixFrames * 8U));
    assert(slowPlayback.observe({ 48, 8, 0 }) == ImplicitFeedbackObservation::Warming);
    assert(slowPlayback.rateQ32() == kSixFrames * 8U);
}

void reportsSignedDifferenceAgainstTheScheduledRate() {
    const ImplicitFeedbackMeter meter = highSpeedMeter();
    constexpr auto kOneFrame = static_cast<int64_t>(kQ32One);
    assert(meter.correctionQ32({ 193, 32, 0 }, kSixFrames, kSixFrames) == kOneFrame);
    assert(meter.correctionQ32({ 190, 32, 0 }, kSixFrames, kSixFrames) == -2 * kOneFrame);
}

void chargesARateChangeToThePacketsAlreadyScheduled() {
    constexpr auto kOneFrame = static_cast<int64_t>(kQ32One);
    constexpr FeedbackRateQ32 kFaster = kSixFrames + kQ32One / 32U;
    ImplicitFeedbackMeter playbackAhead = highSpeedMeter();
    for (int packet = 0; packet < 64; ++packet) {
        playbackAhead.onPacketScheduled();
    }
    assert(playbackAhead.observe({ 192, 24, 8 }) == ImplicitFeedbackObservation::Implausible);
    // 还有 32 个包按旧速率排入，每个少 1/32 帧
    assert(playbackAhead.correctionQ32({ 192, 32, 0 }, kSixFrames, kFaster) == kOneFrame);

    ImplicitFeedbackMeter captureAhead = highSpeedMeter();
    assert(captureAhead.observe({ 192, 32, 0 }) == ImplicitFeedbackObservation::Warming);
    // 对应的包还没排入，之后会按新速率多发，这里先扣掉
    assert(captureAhead.correctionQ32({ 192, 32, 0 }, kSixFrames, kFaster) == -kOneFrame);
    // 出错的批次没有帧数，但这段时间同样已经过去
    captureAhead.onBatchElapsed({ 0, 0, 32 });
    assert(captureAhead.correctionQ32({ 192, 32, 0 }, kSixFrames, kFaster) == -2 * kOneFrame);
}

} // namespace

int main() {
    rejectsUnusableConfiguration();
    waitsForEnoughHistoryBeforeReportingARate();
    ignoresBatchesThatCannotBeAClock();
    measuresOnlyPacketsWithKnownLength();
    convertsBetweenServiceIntervals();
    reportsSignedDifferenceAgainstTheScheduledRate();
    chargesARateChangeToThePacketsAlreadyScheduled();
    return 0;
}
