#pragma once

#include "usb/feedback/usb_feedback_in_transfer_set.h"
#include "usb/feedback/usb_feedback_types.h"

#include <array>
#include <cstddef>
#include <cstdint>

namespace neri::usb::feedback {

/** 间隔以总线单位计：全速为 1 ms 帧，高速为 125 us 微帧 */
struct ImplicitFeedbackMeterConfig {
    uint32_t busUnitsPerSecond = 0;
    uint32_t captureIntervalUnits = 0;
    uint32_t playbackIntervalUnits = 0;
};

enum class ImplicitFeedbackObservation {
    /** 录音端还没有送出数据 */
    Empty,
    /** 帧数明显偏离标称值，不能当作时钟 */
    Implausible,
    /** 统计时间还太短，1 帧的取整误差过大 */
    Warming,
    Ready
};

/**
 * 隐式反馈：录音端每个间隔送来多少帧，DAC 在同一时钟下就消耗多少帧
 *
 * 只用估计出的速率会让误差不断累积，所以锁定后每批都要把实际帧数与发包速率的差值
 * 交给发包调度器。差值只取决于间隔数，与回调到达的时刻无关
 */
class ImplicitFeedbackMeter {
public:
    bool configure(const ImplicitFeedbackMeterConfig& config, FeedbackRateQ32 nominalRateQ32);
    void reset();

    ImplicitFeedbackObservation observe(const FeedbackCaptureCount& count);

    /** 统计窗口内的平均速率，单位为每个播放间隔的帧数 */
    [[nodiscard]] FeedbackRateQ32 rateQ32() const;

    /** 一批录音与发包速率相差的帧数（Q32，可为负），长度未知的包视为没有差值 */
    [[nodiscard]] int64_t correctionQ32(
        const FeedbackCaptureCount& count,
        FeedbackRateQ32 scheduledRateQ32
    ) const;

private:
    struct Batch {
        uint32_t frames = 0;
        uint32_t busUnits = 0;
    };

    static constexpr size_t kWindowBatches = 256;

    [[nodiscard]] uint64_t spanQ32(FeedbackRateQ32 rateQ32, uint64_t busUnits) const;
    void pushBatch(const Batch& batch);

    ImplicitFeedbackMeterConfig config_;
    FeedbackRateQ32 nominalRateQ32_ = 0;
    std::array<Batch, kWindowBatches> window_ {};
    size_t windowNext_ = 0;
    size_t windowSize_ = 0;
    uint64_t windowFrames_ = 0;
    uint64_t windowBusUnits_ = 0;
    bool configured_ = false;
};

} // namespace neri::usb::feedback
