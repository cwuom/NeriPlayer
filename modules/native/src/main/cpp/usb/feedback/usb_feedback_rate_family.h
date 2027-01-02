#pragma once

#include "usb/feedback/usb_feedback_types.h"

#include <cstdint>

namespace neri::usb::feedback {

/**
 * 44.1 kHz 与 48 kHz 两族只差约 8.8%，落在反馈允许的偏差之内，估计器会把它当成正常时钟
 *
 * 反馈值对应另一族时返回 DAC 的实际采样率，其余情况返回 0
 */
uint32_t otherFamilySampleRate(
    uint32_t requestedSampleRate,
    FeedbackRateQ32 measuredRateQ32,
    FeedbackRateQ32 nominalRateQ32
);

} // namespace neri::usb::feedback
