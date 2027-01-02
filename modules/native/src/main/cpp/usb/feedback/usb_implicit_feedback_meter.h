#pragma once

#include "usb/feedback/usb_feedback_in_transfer_set.h"
#include "usb/feedback/usb_feedback_types.h"

#include <array>
#include <cstddef>
#include <cstdint>

namespace neri::usb::feedback {

/** 一个服务间隔最多 8 个总线单位，高速下为 1 ms */
inline constexpr uint32_t kMaximumImplicitFeedbackIntervalUnits = 8;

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
 * 交给发包调度器。差值只取决于间隔数，与回调到达的时刻和先后顺序无关
 */
class ImplicitFeedbackMeter {
public:
    bool configure(const ImplicitFeedbackMeterConfig& config, FeedbackRateQ32 nominalRateQ32);
    void reset();

    /** 重新统计速率，已排入但尚未结算的时长不变 */
    void forgetWindow();

    /** 每排入一个播放包调用一次 */
    void onPacketScheduled();

    ImplicitFeedbackObservation observe(const FeedbackCaptureCount& count);

    /** 记录一批录音的时间已经过去；整批出错、无法交给 observe 时单独调用 */
    void onBatchElapsed(const FeedbackCaptureCount& count);

    /** 统计窗口内的平均速率，单位为每个播放间隔的帧数 */
    [[nodiscard]] FeedbackRateQ32 rateQ32() const;

    /**
     * 一批录音与已发播放包相差的帧数（Q32，可为负），长度未知的包视为没有差值
     *
     * 录音与播放的回调不会一一对应，这批录音对应的播放包可能是按旧速率发出的，
     * 所以速率变化时还要补上已排入、但尚未与录音结算的那些包
     */
    [[nodiscard]] int64_t correctionQ32(
        const FeedbackCaptureCount& count,
        FeedbackRateQ32 previousRateQ32,
        FeedbackRateQ32 currentRateQ32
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
    /** 已排入的播放时长减去已到达的录音时长，录音先到时为负 */
    int64_t unsettledBusUnits_ = 0;
    bool configured_ = false;
};

} // namespace neri::usb::feedback
