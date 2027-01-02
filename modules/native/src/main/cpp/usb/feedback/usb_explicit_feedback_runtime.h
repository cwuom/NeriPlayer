#pragma once

#include "usb/feedback/usb_feedback_decoder.h"
#include "usb/feedback/usb_feedback_format_shift.h"
#include "usb/feedback/usb_feedback_in_transfer_set.h"
#include "usb/feedback/usb_feedback_stream_gate.h"
#include "usb/feedback/usb_implicit_feedback_meter.h"

#include <cstdint>
#include <mutex>

namespace neri::usb::feedback {

enum class ExplicitFeedbackRuntimeState {
    Disabled,
    Ready,
    Acquiring,
    Streaming,
    Stopped,
    Failed
};

enum class ExplicitFeedbackRuntimeFailure {
    None,
    InvalidConfiguration,
    TransferCancelled,
    TransferFailed,
    DeviceDetached,
    FeedbackClock,
    /** DAC 一直按另一族采样率运行，继续播放会变调 */
    RateMismatch,
    PacketCapacity,
    InternalInvariant
};

struct ExplicitFeedbackRuntimeConfig {
    uint64_t generation = 0;
    FeedbackDecodeProfile decodeProfile;
    FeedbackRateQ32 nominalRateQ32 = 0;
    int64_t expectedReportPeriodNs = 0;
    uint32_t frameBytes = 0;
    uint32_t endpointCapacityBytes = 0;
    uint32_t bootstrapPacketLimit = 0;
    bool zeroLengthFeedbackPermitted = true;
    /** 为真时不解码反馈值，改用录音端的帧数作为时钟 */
    bool implicitFeedback = false;
    ImplicitFeedbackMeterConfig implicitMeter;
    /** 向 DAC 请求的采样率，为 0 时不检查实际采样率 */
    uint32_t requestedSampleRate = 0;
};

/** 锁定前允许排入的静音包数，覆盖等待反馈的最长时间 */
uint32_t feedbackBootstrapPacketLimit(
    int64_t expectedReportPeriodNs,
    bool implicitFeedback,
    uint32_t packetsPerSecond,
    uint32_t packetsInFlight
);

struct ExplicitFeedbackRuntimeSnapshot {
    ExplicitFeedbackRuntimeState state = ExplicitFeedbackRuntimeState::Disabled;
    ExplicitFeedbackRuntimeFailure failure = ExplicitFeedbackRuntimeFailure::None;
    uint64_t generation = 0;
    bool configured = false;
    bool running = false;
    bool feedbackReady = false;
    bool realPcmReleased = false;
    bool reusableAfterStop = false;
    bool terminalFailure = false;
    uint64_t validPackets = 0;
    uint64_t invalidPackets = 0;
    uint64_t zeroLengthPackets = 0;
    uint64_t transferErrors = 0;
    uint64_t staleCallbacks = 0;
    uint32_t consecutiveTransferErrors = 0;
    uint64_t longGapReacquisitions = 0;
    uint64_t lastRawValue = 0;
    uint32_t lastPayloadBytes = 0;
    int formatShift = FeedbackFormatShift::kUnknown;
    FeedbackEstimatorSnapshot estimator;
    FeedbackStreamGateSnapshot gate;
    /** 反馈显示的另一族采样率，没有发现不符时为 0 */
    uint32_t mismatchedSampleRate = 0;
};

/** 两种反馈来源共用同一套时钟状态机和首次锁定前的静音门控 */
class ExplicitFeedbackRuntime final : public FeedbackInCompletionConsumer {
public:
    bool configure(const ExplicitFeedbackRuntimeConfig& config);
    bool start(int64_t startedAtNs);
    bool tick(int64_t nowNs);
    StreamGatePacket nextPacket(bool playerPcmAvailable);
    void stop();

    bool onFeedbackInCompletion(
        const FeedbackInCompletion& completion
    ) override;

    [[nodiscard]] ExplicitFeedbackRuntimeSnapshot snapshot() const;

private:
    bool failLocked(ExplicitFeedbackRuntimeFailure failure);
    bool handleReportLocked(const FeedbackInCompletion& completion);
    bool handleCaptureLocked(const FeedbackInCompletion& completion);
    bool handleIdleReportLocked(int64_t receivedAtNs);
    bool acceptSampleLocked(const NormalizedFeedbackSample& sample);
    void settleCaptureLocked(const FeedbackCaptureCount& capture, FeedbackRateQ32 previousRateQ32);
    bool shouldReacquireAfterLongGapLocked(int64_t receivedAtNs) const;
    bool restartAcquisitionLocked(int64_t startedAtNs);
    bool resetAcquisitionLocked(int64_t startedAtNs);
    bool restartGateLocked(int64_t startedAtNs);
    void forgetMeasurementsLocked();
    bool rateSwitchExpiredLocked(int64_t nowNs) const;
    /** 估计值稳定后调用，返回 DAC 是否还没有换到请求的采样率 */
    bool mustWaitForRateSwitchLocked(FeedbackRateQ32 stableRateQ32);
    bool holdForRateSwitchLocked(int64_t receivedAtNs);
    void updateStateLocked();
    bool handleRejectedSampleLocked(int64_t receivedAtNs);
    static void incrementSaturated(uint64_t* value);

    mutable std::mutex mutex_;
    ExplicitFeedbackRuntimeConfig config_;
    FeedbackEstimator estimator_;
    FeedbackFormatShift formatShift_;
    ImplicitFeedbackMeter implicitMeter_;
    FeedbackStreamGate gate_;
    ExplicitFeedbackRuntimeState state_ = ExplicitFeedbackRuntimeState::Disabled;
    ExplicitFeedbackRuntimeFailure failure_ = ExplicitFeedbackRuntimeFailure::None;
    bool configured_ = false;
    bool running_ = false;
    bool reusableAfterStop_ = false;
    uint64_t validPackets_ = 0;
    uint64_t invalidPackets_ = 0;
    uint64_t zeroLengthPackets_ = 0;
    uint64_t transferErrors_ = 0;
    uint64_t staleCallbacks_ = 0;
    uint32_t consecutiveTransferErrors_ = 0;
    uint64_t longGapReacquisitions_ = 0;
    uint64_t lastRawValue_ = 0;
    uint32_t lastPayloadBytes_ = 0;
    /** 开始等待 DAC 切换时钟的时刻，没有等待时为负 */
    int64_t rateMismatchSinceNs_ = -1;
    uint32_t mismatchedSampleRate_ = 0;
    /** 首次稳定的速率不属于任何一族时只重测一次，避免一直不开始播放 */
    bool unusualRateRemeasured_ = false;
    bool hasTerminalGateSnapshot_ = false;
    FeedbackStreamGateSnapshot terminalGateSnapshot_;
};

const char* explicitFeedbackRuntimeStateName(ExplicitFeedbackRuntimeState state);
const char* explicitFeedbackRuntimeFailureName(ExplicitFeedbackRuntimeFailure failure);

} // namespace neri::usb::feedback
