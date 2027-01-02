#include "usb/feedback/usb_feedback_rate_family.h"

#include "usb/feedback/usb_feedback_rate_math.h"

namespace neri::usb::feedback {
namespace {

// 48000 / 44100 = 160 / 147
constexpr uint32_t kFamily48Ratio = 160;
constexpr uint32_t kFamily44Ratio = 147;
constexpr uint32_t kFamily44Base = 11025;
constexpr uint32_t kFamily48Base = 12000;
// 晶振误差不超过几百 ppm，余量留给隐式反馈的取整误差
constexpr uint32_t kFamilyTolerancePpm = 3'000;

} // namespace

uint32_t otherFamilySampleRate(
    uint32_t requestedSampleRate,
    FeedbackRateQ32 measuredRateQ32,
    FeedbackRateQ32 nominalRateQ32
) {
    if (requestedSampleRate == 0 || measuredRateQ32 == 0 ||
        nominalRateQ32 == 0 || nominalRateQ32 > kMaxSupportedRateQ32) {
        return 0;
    }
    uint32_t numerator = 0;
    uint32_t denominator = 0;
    if (requestedSampleRate % kFamily44Base == 0) {
        numerator = kFamily48Ratio;
        denominator = kFamily44Ratio;
    } else if (requestedSampleRate % kFamily48Base == 0) {
        numerator = kFamily44Ratio;
        denominator = kFamily48Ratio;
    } else {
        return 0;
    }
    uint32_t deviationPpm = 0;
    const FeedbackRateQ32 otherRateQ32 = nominalRateQ32 * numerator / denominator;
    if (computeRateDeltaPpm(measuredRateQ32, otherRateQ32, &deviationPpm) != FeedbackMathStatus::Ok ||
        deviationPpm > kFamilyTolerancePpm) {
        return 0;
    }
    return requestedSampleRate / denominator * numerator;
}

} // namespace neri::usb::feedback
