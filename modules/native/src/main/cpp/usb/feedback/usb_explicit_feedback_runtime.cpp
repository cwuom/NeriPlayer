#include "usb/feedback/usb_explicit_feedback_runtime.h"

#include "usb/feedback/usb_feedback_rate_family.h"

#include <algorithm>
#include <limits>

namespace neri::usb::feedback {
namespace {

constexpr uint32_t kMaximumConsecutiveTransferErrors = 8;
// 录音每批只有几毫秒，短时丢包交给时钟保持处理
constexpr uint32_t kMaximumConsecutiveCaptureErrors = 64;
constexpr int64_t kMinimumAcquireTimeoutNs = 250'000'000;
// 录音端要先启动转换器，第一批数据比反馈值来得晚
constexpr int64_t kMinimumImplicitAcquireTimeoutNs = 1'000'000'000;
// 有些 DAC 收到采样率请求后要过几百毫秒才真正切换时钟
constexpr int64_t kMaximumRateSwitchNs = 1'000'000'000;
// 切换之后还要收到几份反馈才能锁定，报告周期很长时按周期数等待
constexpr uint16_t kMinimumRateSwitchPeriods = 16;
// 静音包比总线提前排入，预算多留一段，保证先触发的是获取超时
constexpr int64_t kBootstrapMarginNs = 500'000'000;
constexpr uint16_t kMinimumAcquireTimeoutPeriods = 64;
constexpr int64_t kMinimumSoftMissNs = 32'000'000;
constexpr uint16_t kMinimumSoftMissPeriods = 8;
constexpr int64_t kMinimumHardHoldoverNs = 500'000'000;
constexpr uint16_t kMinimumHardHoldoverPeriods = 64;

uint16_t periodsForMinimumDuration(
    int64_t expectedReportPeriodNs,
    int64_t minimumDurationNs,
    uint16_t minimumPeriods
) {
    if (expectedReportPeriodNs <= 0) {
        return minimumPeriods;
    }
    const auto expectedPeriod = static_cast<uint64_t>(expectedReportPeriodNs);
    const uint64_t durationPeriods =
        (static_cast<uint64_t>(minimumDurationNs) + expectedPeriod - 1U) /
        expectedPeriod;
    const uint64_t boundedPeriods = std::clamp<uint64_t>(
        std::max<uint64_t>(durationPeriods, minimumPeriods),
        minimumPeriods,
        std::numeric_limits<uint16_t>::max()
    );
    return static_cast<uint16_t>(boundedPeriods);
}

FeedbackEstimatorConfig estimatorConfig() {
    return FeedbackEstimatorConfig {
        100'000,
        10'000,
        2'000,
        5,
        2,
        3
    };
}

uint16_t rateSwitchTimeoutPeriods(int64_t expectedReportPeriodNs) {
    return periodsForMinimumDuration(
        expectedReportPeriodNs, kMaximumRateSwitchNs, kMinimumRateSwitchPeriods
    );
}

uint16_t acquireTimeoutPeriods(
    int64_t expectedReportPeriodNs,
    bool implicitFeedback,
    bool waitingForRateSwitch
) {
    const uint16_t periods = periodsForMinimumDuration(
        expectedReportPeriodNs,
        implicitFeedback ? kMinimumImplicitAcquireTimeoutNs : kMinimumAcquireTimeoutNs,
        kMinimumAcquireTimeoutPeriods
    );
    // 等待切换由单独的截止时间结束，获取超时不能比它更早
    return waitingForRateSwitch
        ? std::max(periods, rateSwitchTimeoutPeriods(expectedReportPeriodNs))
        : periods;
}

FeedbackClockConfig clockConfig(
    const ExplicitFeedbackRuntimeConfig& config,
    bool waitingForRateSwitch = false
) {
    const int64_t expectedReportPeriodNs = config.expectedReportPeriodNs;
    return FeedbackClockConfig {
        expectedReportPeriodNs,
        acquireTimeoutPeriods(
            expectedReportPeriodNs, config.implicitFeedback, waitingForRateSwitch
        ),
        periodsForMinimumDuration(
            expectedReportPeriodNs,
            kMinimumSoftMissNs,
            kMinimumSoftMissPeriods
        ),
        periodsForMinimumDuration(
            expectedReportPeriodNs,
            kMinimumHardHoldoverNs,
            kMinimumHardHoldoverPeriods
        ),
        3,
        2'000,
        1'000
    };
}

int64_t longGapReacquisitionThresholdNs(const ExplicitFeedbackRuntimeConfig& runtimeConfig) {
    const int64_t expectedReportPeriodNs = runtimeConfig.expectedReportPeriodNs;
    if (expectedReportPeriodNs <= 0) {
        return std::numeric_limits<int64_t>::max();
    }
    const FeedbackClockConfig config = clockConfig(runtimeConfig);
    // 重获阈值必须严格小于硬保持超时(softMiss+hardHoldover),否则事件循环每 1-10ms 的
    // 周期 tick 会先在同一时刻判定 HoldoverTimeout 拆流,使原地重获形同虚设(#U1)
    // 取 hardHoldover 的一半,保证阈值仍大于 softMiss(落在保持窗口内),且余量远大于 tick 周期
    const uint64_t periods = static_cast<uint64_t>(config.softMissPeriods) +
        static_cast<uint64_t>(config.hardHoldoverPeriods) / 2U;
    const auto expectedPeriod = static_cast<uint64_t>(expectedReportPeriodNs);
    const auto maximum = static_cast<uint64_t>(std::numeric_limits<int64_t>::max());
    if (periods == 0 || expectedPeriod > maximum / periods) {
        return std::numeric_limits<int64_t>::max();
    }
    return static_cast<int64_t>(expectedPeriod * periods);
}

bool configurationValid(const ExplicitFeedbackRuntimeConfig& config) {
    return config.generation > 0 &&
        (config.implicitFeedback || isFeedbackDecodeProfileSupported(config.decodeProfile)) &&
        config.nominalRateQ32 > 0 &&
        config.nominalRateQ32 <= kMaxSupportedRateQ32 &&
        config.expectedReportPeriodNs > 0 &&
        config.frameBytes > 0 &&
        config.endpointCapacityBytes >= config.frameBytes &&
        config.bootstrapPacketLimit > 0;
}

} // namespace

uint32_t feedbackBootstrapPacketLimit(
    int64_t expectedReportPeriodNs,
    bool implicitFeedback,
    uint32_t packetsPerSecond,
    uint32_t packetsInFlight
) {
    const uint64_t periods = acquireTimeoutPeriods(expectedReportPeriodNs, implicitFeedback, true);
    const uint64_t longestWaitMs = (periods *
        static_cast<uint64_t>(std::max<int64_t>(expectedReportPeriodNs, 0)) +
        static_cast<uint64_t>(kBootstrapMarginNs)) / 1'000'000U;
    const uint64_t packets = longestWaitMs * packetsPerSecond / 1'000U + packetsInFlight;
    return static_cast<uint32_t>(
        std::min<uint64_t>(packets, std::numeric_limits<uint32_t>::max())
    );
}

bool ExplicitFeedbackRuntime::configure(
    const ExplicitFeedbackRuntimeConfig& config
) {
    std::lock_guard<std::mutex> guard(mutex_);
    configured_ = false;
    running_ = false;
    reusableAfterStop_ = false;
    state_ = ExplicitFeedbackRuntimeState::Disabled;
    failure_ = ExplicitFeedbackRuntimeFailure::None;
    validPackets_ = 0;
    invalidPackets_ = 0;
    zeroLengthPackets_ = 0;
    transferErrors_ = 0;
    staleCallbacks_ = 0;
    consecutiveTransferErrors_ = 0;
    longGapReacquisitions_ = 0;
    lastRawValue_ = 0;
    lastPayloadBytes_ = 0;
    formatShift_.reset();
    rateMismatchSinceNs_ = -1;
    mismatchedSampleRate_ = 0;
    unusualRateRemeasured_ = false;
    hasTerminalGateSnapshot_ = false;
    terminalGateSnapshot_ = {};

    if (!configurationValid(config) ||
        !estimator_.configure(estimatorConfig(), config.nominalRateQ32) ||
        (config.implicitFeedback &&
            !implicitMeter_.configure(config.implicitMeter, config.nominalRateQ32)) ||
        !gate_.configure(
            clockConfig(config),
            config.nominalRateQ32,
            config.frameBytes,
            config.endpointCapacityBytes,
            config.bootstrapPacketLimit
        )) {
        state_ = ExplicitFeedbackRuntimeState::Failed;
        failure_ = ExplicitFeedbackRuntimeFailure::InvalidConfiguration;
        return false;
    }

    config_ = config;
    configured_ = true;
    state_ = ExplicitFeedbackRuntimeState::Ready;
    return true;
}

bool ExplicitFeedbackRuntime::start(int64_t startedAtNs) {
    std::lock_guard<std::mutex> guard(mutex_);
    if (!configured_ || running_ || state_ != ExplicitFeedbackRuntimeState::Ready ||
        gate_.start(startedAtNs) != FeedbackMathStatus::Ok) {
        return failLocked(ExplicitFeedbackRuntimeFailure::InternalInvariant);
    }
    running_ = true;
    reusableAfterStop_ = false;
    hasTerminalGateSnapshot_ = false;
    terminalGateSnapshot_ = {};
    state_ = ExplicitFeedbackRuntimeState::Acquiring;
    return true;
}

bool ExplicitFeedbackRuntime::tick(int64_t nowNs) {
    std::lock_guard<std::mutex> guard(mutex_);
    if (!running_) {
        return state_ != ExplicitFeedbackRuntimeState::Failed;
    }
    if (rateSwitchExpiredLocked(nowNs)) {
        return failLocked(ExplicitFeedbackRuntimeFailure::RateMismatch);
    }
    const FeedbackMathStatus status = gate_.onTick(nowNs);
    if (gate_.snapshot().terminalFailure || status == FeedbackMathStatus::NotReady) {
        return failLocked(ExplicitFeedbackRuntimeFailure::FeedbackClock);
    }
    if (status != FeedbackMathStatus::Ok) {
        return failLocked(ExplicitFeedbackRuntimeFailure::InternalInvariant);
    }
    updateStateLocked();
    return true;
}

StreamGatePacket ExplicitFeedbackRuntime::nextPacket(bool playerPcmAvailable) {
    std::lock_guard<std::mutex> guard(mutex_);
    if (!running_ || state_ == ExplicitFeedbackRuntimeState::Failed) {
        StreamGatePacket result;
        result.status = state_ == ExplicitFeedbackRuntimeState::Failed
            ? StreamGatePacketStatus::TerminalFailure
            : StreamGatePacketStatus::NotRunning;
        return result;
    }
    StreamGatePacket result = gate_.next(playerPcmAvailable);
    if (config_.implicitFeedback && result.packet.status == FeedbackMathStatus::Ok) {
        implicitMeter_.onPacketScheduled();
    }
    if (result.status == StreamGatePacketStatus::TerminalFailure) {
        failLocked(
            result.packet.status == FeedbackMathStatus::CapacityExceeded
                ? ExplicitFeedbackRuntimeFailure::PacketCapacity
                : ExplicitFeedbackRuntimeFailure::FeedbackClock
        );
    }
    updateStateLocked();
    return result;
}

void ExplicitFeedbackRuntime::stop() {
    std::lock_guard<std::mutex> guard(mutex_);
    if (state_ != ExplicitFeedbackRuntimeState::Stopped) {
        const FeedbackClockState clockState = gate_.snapshot().clock.state;
        reusableAfterStop_ = state_ != ExplicitFeedbackRuntimeState::Failed &&
            validPackets_ > 0 &&
            (clockState == FeedbackClockState::Locked ||
                clockState == FeedbackClockState::Holdover);
    }
    running_ = false;
    gate_.stop();
    if (state_ != ExplicitFeedbackRuntimeState::Failed) {
        state_ = ExplicitFeedbackRuntimeState::Stopped;
    }
}

bool ExplicitFeedbackRuntime::onFeedbackInCompletion(
    const FeedbackInCompletion& completion
) {
    std::lock_guard<std::mutex> guard(mutex_);
    if (completion.status == FeedbackInCompletionStatus::StaleGeneration ||
        completion.generation != config_.generation) {
        incrementSaturated(&staleCallbacks_);
        return false;
    }
    if (!running_) {
        return false;
    }

    switch (completion.status) {
        case FeedbackInCompletionStatus::Completed:
            consecutiveTransferErrors_ = 0;
            return config_.implicitFeedback
                ? handleCaptureLocked(completion)
                : handleReportLocked(completion);
        case FeedbackInCompletionStatus::Cancelled:
            return failLocked(ExplicitFeedbackRuntimeFailure::TransferCancelled);
        case FeedbackInCompletionStatus::NoDevice:
            return failLocked(ExplicitFeedbackRuntimeFailure::DeviceDetached);
        case FeedbackInCompletionStatus::TransferError:
        case FeedbackInCompletionStatus::PacketError:
        case FeedbackInCompletionStatus::InvalidLength:
            incrementSaturated(&transferErrors_);
            if (consecutiveTransferErrors_ != std::numeric_limits<uint32_t>::max()) {
                ++consecutiveTransferErrors_;
            }
            if (consecutiveTransferErrors_ >= (config_.implicitFeedback
                    ? kMaximumConsecutiveCaptureErrors
                    : kMaximumConsecutiveTransferErrors)) {
                return failLocked(ExplicitFeedbackRuntimeFailure::TransferFailed);
            }
            if (config_.implicitFeedback) {
                implicitMeter_.onBatchElapsed(completion.capture);
            }
            return handleRejectedSampleLocked(completion.receivedAtNs);
        case FeedbackInCompletionStatus::StaleGeneration:
            return false;
    }
    return failLocked(ExplicitFeedbackRuntimeFailure::InternalInvariant);
}

bool ExplicitFeedbackRuntime::handleIdleReportLocked(int64_t receivedAtNs) {
    if (rateSwitchExpiredLocked(receivedAtNs)) {
        return failLocked(ExplicitFeedbackRuntimeFailure::RateMismatch);
    }
    const FeedbackMathStatus status = gate_.onTick(receivedAtNs);
    if (gate_.snapshot().terminalFailure || status == FeedbackMathStatus::NotReady) {
        return failLocked(ExplicitFeedbackRuntimeFailure::FeedbackClock);
    }
    updateStateLocked();
    return true;
}

bool ExplicitFeedbackRuntime::handleReportLocked(const FeedbackInCompletion& completion) {
    if (completion.payloadBytes == 0 && config_.zeroLengthFeedbackPermitted) {
        incrementSaturated(&zeroLengthPackets_);
        lastPayloadBytes_ = 0;
        return handleIdleReportLocked(completion.receivedAtNs);
    }

    const FeedbackDecodeResult decoded = decodeFeedbackSample(
        config_.decodeProfile,
        FeedbackDecodeInput {
            completion.payload,
            completion.payloadBytes,
            completion.receivedAtNs,
            completion.sequence
        }
    );
    if (decoded.status != FeedbackMathStatus::Ok) {
        incrementSaturated(&invalidPackets_);
        return handleRejectedSampleLocked(completion.receivedAtNs);
    }

    lastRawValue_ = decoded.sample.rawValue;
    lastPayloadBytes_ = static_cast<uint32_t>(decoded.sample.payloadBytesActual);

    if (shouldReacquireAfterLongGapLocked(completion.receivedAtNs) &&
        !restartAcquisitionLocked(completion.receivedAtNs)) {
        return failLocked(ExplicitFeedbackRuntimeFailure::InternalInvariant);
    }

    NormalizedFeedbackSample sample = decoded.sample.normalized;
    sample.rateQ32 = formatShift_.apply(sample.rateQ32, config_.nominalRateQ32);
    if (sample.rateQ32 == 0) {
        incrementSaturated(&invalidPackets_);
        return handleRejectedSampleLocked(completion.receivedAtNs);
    }
    return acceptSampleLocked(sample);
}

bool ExplicitFeedbackRuntime::handleCaptureLocked(const FeedbackInCompletion& completion) {
    const FeedbackCaptureCount& capture = completion.capture;
    if (capture.frames > 0 && shouldReacquireAfterLongGapLocked(completion.receivedAtNs) &&
        !restartAcquisitionLocked(completion.receivedAtNs)) {
        return failLocked(ExplicitFeedbackRuntimeFailure::InternalInvariant);
    }
    switch (implicitMeter_.observe(capture)) {
        case ImplicitFeedbackObservation::Empty:
            incrementSaturated(&zeroLengthPackets_);
            return handleIdleReportLocked(completion.receivedAtNs);
        case ImplicitFeedbackObservation::Implausible:
            incrementSaturated(&invalidPackets_);
            return handleRejectedSampleLocked(completion.receivedAtNs);
        case ImplicitFeedbackObservation::Warming:
            return handleIdleReportLocked(completion.receivedAtNs);
        case ImplicitFeedbackObservation::Ready:
            break;
    }
    lastRawValue_ = capture.frames;
    const FeedbackRateQ32 previousRateQ32 = gate_.snapshot().scheduler.rateQ32;
    if (!acceptSampleLocked(NormalizedFeedbackSample {
            implicitMeter_.rateQ32(),
            completion.receivedAtNs,
            completion.sequence
        })) {
        return false;
    }
    settleCaptureLocked(capture, previousRateQ32);
    return true;
}

bool ExplicitFeedbackRuntime::acceptSampleLocked(const NormalizedFeedbackSample& sample) {
    if (rateSwitchExpiredLocked(sample.receivedAtNs)) {
        return failLocked(ExplicitFeedbackRuntimeFailure::RateMismatch);
    }
    const FeedbackEstimateResult estimate = estimator_.ingest(sample);
    const bool acquiring = gate_.snapshot().clock.state == FeedbackClockState::Acquiring;
    if (estimate.status != FeedbackEstimateStatus::Accepted) {
        incrementSaturated(&invalidPackets_);
        // 锁定前的突变说明 DAC 正在切换时钟，旧样本会让新速率一直被当作异常值
        if (acquiring && estimate.status == FeedbackEstimateStatus::LocalOutlier) {
            if (mismatchedSampleRate_ != 0) {
                return resetAcquisitionLocked(sample.receivedAtNs) ||
                    failLocked(ExplicitFeedbackRuntimeFailure::InternalInvariant);
            }
            // 不重新计时，否则持续抖动会让获取超时永远不触发
            forgetMeasurementsLocked();
        }
        return handleRejectedSampleLocked(sample.receivedAtNs);
    }
    incrementSaturated(&validPackets_);
    if (acquiring && estimate.stable) {
        if (mustWaitForRateSwitchLocked(estimate.trustedRateQ32)) {
            return holdForRateSwitchLocked(sample.receivedAtNs);
        }
        // 起播时切换过时钟，平均值会停在新旧速率之间，丢掉旧样本再测一次才能认出是哪一族
        if (!unusualRateRemeasured_ &&
            !ratesMatch(estimate.trustedRateQ32, config_.nominalRateQ32)) {
            unusualRateRemeasured_ = true;
            forgetMeasurementsLocked();
            // 首次稳定可能已在获取期限末尾，重测只有一次，所以重新计时也不会无限拖延
            return restartGateLocked(sample.receivedAtNs) ||
                failLocked(ExplicitFeedbackRuntimeFailure::InternalInvariant);
        }
    }
    const FeedbackMathStatus status = gate_.onEstimate(estimate, sample.receivedAtNs);
    if (gate_.snapshot().terminalFailure ||
        (status != FeedbackMathStatus::Ok && status != FeedbackMathStatus::NotReady)) {
        return failLocked(ExplicitFeedbackRuntimeFailure::FeedbackClock);
    }
    updateStateLocked();
    return true;
}

void ExplicitFeedbackRuntime::forgetMeasurementsLocked() {
    estimator_.reset();
    implicitMeter_.forgetWindow();
}

bool ExplicitFeedbackRuntime::rateSwitchExpiredLocked(int64_t nowNs) const {
    return rateMismatchSinceNs_ >= 0 && nowNs - rateMismatchSinceNs_ >=
        config_.expectedReportPeriodNs * rateSwitchTimeoutPeriods(config_.expectedReportPeriodNs);
}

bool ExplicitFeedbackRuntime::mustWaitForRateSwitchLocked(FeedbackRateQ32 stableRateQ32) {
    const uint32_t otherSampleRate = otherFamilySampleRate(
        config_.requestedSampleRate, stableRateQ32, config_.nominalRateQ32
    );
    if (otherSampleRate != 0) {
        mismatchedSampleRate_ = otherSampleRate;
        return true;
    }
    // 切换途中可能短暂停在别的速率上，回到请求的速率才算完成
    if (mismatchedSampleRate_ != 0 && !ratesMatch(stableRateQ32, config_.nominalRateQ32)) {
        return true;
    }
    mismatchedSampleRate_ = 0;
    rateMismatchSinceNs_ = -1;
    return false;
}

// 锁定前只发静音，所以在这里等待不会让用户听到变调的声音
bool ExplicitFeedbackRuntime::holdForRateSwitchLocked(int64_t receivedAtNs) {
    if (rateMismatchSinceNs_ < 0) {
        rateMismatchSinceNs_ = receivedAtNs;
    }
    return resetAcquisitionLocked(receivedAtNs) ||
        failLocked(ExplicitFeedbackRuntimeFailure::InternalInvariant);
}

void ExplicitFeedbackRuntime::settleCaptureLocked(
    const FeedbackCaptureCount& capture,
    FeedbackRateQ32 previousRateQ32
) {
    const FeedbackStreamGateSnapshot gate = gate_.snapshot();
    // 锁定前只发静音，此时的差值不影响之后的播放
    if (gate.clock.state == FeedbackClockState::Acquiring) {
        return;
    }
    gate_.addCorrection(implicitMeter_.correctionQ32(
        capture, previousRateQ32, gate.scheduler.rateQ32
    ));
}

ExplicitFeedbackRuntimeSnapshot ExplicitFeedbackRuntime::snapshot() const {
    std::lock_guard<std::mutex> guard(mutex_);
    const FeedbackStreamGateSnapshot gate = hasTerminalGateSnapshot_
        ? terminalGateSnapshot_
        : gate_.snapshot();
    return ExplicitFeedbackRuntimeSnapshot {
        state_,
        failure_,
        config_.generation,
        configured_,
        running_,
        gate.clock.state == FeedbackClockState::Locked,
        gate.realPcmReleased,
        reusableAfterStop_,
        state_ == ExplicitFeedbackRuntimeState::Failed || gate.terminalFailure,
        validPackets_,
        invalidPackets_,
        zeroLengthPackets_,
        transferErrors_,
        staleCallbacks_,
        consecutiveTransferErrors_,
        longGapReacquisitions_,
        lastRawValue_,
        lastPayloadBytes_,
        formatShift_.shift(),
        estimator_.snapshot(),
        gate,
        mismatchedSampleRate_
    };
}

bool ExplicitFeedbackRuntime::failLocked(
    ExplicitFeedbackRuntimeFailure failure
) {
    if (failure_ == ExplicitFeedbackRuntimeFailure::None) {
        failure_ = failure;
    }
    if (!hasTerminalGateSnapshot_) {
        terminalGateSnapshot_ = gate_.snapshot();
        hasTerminalGateSnapshot_ = true;
    }
    running_ = false;
    reusableAfterStop_ = false;
    state_ = ExplicitFeedbackRuntimeState::Failed;
    gate_.stop();
    return false;
}

bool ExplicitFeedbackRuntime::shouldReacquireAfterLongGapLocked(
    int64_t receivedAtNs
) const {
    const FeedbackStreamGateSnapshot snapshot = gate_.snapshot();
    const int64_t lastValidSampleNs = snapshot.clock.lastValidSampleNs;
    if (!snapshot.running || !snapshot.realPcmReleased || receivedAtNs < 0 ||
        lastValidSampleNs < 0 || receivedAtNs < lastValidSampleNs) {
        return false;
    }
    const int64_t thresholdNs = longGapReacquisitionThresholdNs(config_);
    return receivedAtNs - lastValidSampleNs >= thresholdNs;
}

bool ExplicitFeedbackRuntime::restartAcquisitionLocked(int64_t startedAtNs) {
    rateMismatchSinceNs_ = -1;
    mismatchedSampleRate_ = 0;
    unusualRateRemeasured_ = false;
    if (!resetAcquisitionLocked(startedAtNs)) {
        return false;
    }
    incrementSaturated(&longGapReacquisitions_);
    return true;
}

bool ExplicitFeedbackRuntime::resetAcquisitionLocked(int64_t startedAtNs) {
    estimator_.reset();
    implicitMeter_.reset();
    return restartGateLocked(startedAtNs);
}

// 不清除已排入但尚未结算的时长，锁定后还要据此修正这些包多发或少发的帧
bool ExplicitFeedbackRuntime::restartGateLocked(int64_t startedAtNs) {
    gate_.stop();
    if (!gate_.configure(
            clockConfig(config_, rateMismatchSinceNs_ >= 0),
            config_.nominalRateQ32,
            config_.frameBytes,
            config_.endpointCapacityBytes,
            config_.bootstrapPacketLimit
        ) || gate_.start(startedAtNs) != FeedbackMathStatus::Ok) {
        return false;
    }
    consecutiveTransferErrors_ = 0;
    reusableAfterStop_ = false;
    hasTerminalGateSnapshot_ = false;
    terminalGateSnapshot_ = {};
    state_ = ExplicitFeedbackRuntimeState::Acquiring;
    return true;
}

void ExplicitFeedbackRuntime::updateStateLocked() {
    const FeedbackStreamGateSnapshot snapshot = gate_.snapshot();
    if (snapshot.terminalFailure) {
        failLocked(ExplicitFeedbackRuntimeFailure::FeedbackClock);
    } else if (snapshot.realPcmReleased) {
        state_ = ExplicitFeedbackRuntimeState::Streaming;
    } else if (running_) {
        state_ = ExplicitFeedbackRuntimeState::Acquiring;
    }
}

bool ExplicitFeedbackRuntime::handleRejectedSampleLocked(int64_t receivedAtNs) {
    if (rateSwitchExpiredLocked(receivedAtNs)) {
        return failLocked(ExplicitFeedbackRuntimeFailure::RateMismatch);
    }
    const FeedbackMathStatus status = gate_.onRejectedSample(receivedAtNs);
    if (gate_.snapshot().terminalFailure || status == FeedbackMathStatus::NotReady) {
        return failLocked(ExplicitFeedbackRuntimeFailure::FeedbackClock);
    }
    if (status != FeedbackMathStatus::Ok) {
        return failLocked(ExplicitFeedbackRuntimeFailure::InternalInvariant);
    }
    updateStateLocked();
    return true;
}

void ExplicitFeedbackRuntime::incrementSaturated(uint64_t* value) {
    if (value != nullptr && *value != std::numeric_limits<uint64_t>::max()) {
        ++(*value);
    }
}

const char* explicitFeedbackRuntimeStateName(ExplicitFeedbackRuntimeState state) {
    switch (state) {
        case ExplicitFeedbackRuntimeState::Disabled: return "disabled";
        case ExplicitFeedbackRuntimeState::Ready: return "ready";
        case ExplicitFeedbackRuntimeState::Acquiring: return "acquiring";
        case ExplicitFeedbackRuntimeState::Streaming: return "streaming";
        case ExplicitFeedbackRuntimeState::Stopped: return "stopped";
        case ExplicitFeedbackRuntimeState::Failed: return "failed";
    }
    return "unknown";
}

const char* explicitFeedbackRuntimeFailureName(
    ExplicitFeedbackRuntimeFailure failure
) {
    switch (failure) {
        case ExplicitFeedbackRuntimeFailure::None: return "none";
        case ExplicitFeedbackRuntimeFailure::InvalidConfiguration:
            return "invalid_configuration";
        case ExplicitFeedbackRuntimeFailure::TransferCancelled:
            return "transfer_cancelled";
        case ExplicitFeedbackRuntimeFailure::TransferFailed:
            return "transfer_failed";
        case ExplicitFeedbackRuntimeFailure::DeviceDetached:
            return "device_detached";
        case ExplicitFeedbackRuntimeFailure::FeedbackClock:
            return "feedback_clock";
        case ExplicitFeedbackRuntimeFailure::RateMismatch:
            return "rate_mismatch";
        case ExplicitFeedbackRuntimeFailure::PacketCapacity:
            return "packet_capacity";
        case ExplicitFeedbackRuntimeFailure::InternalInvariant:
            return "internal_invariant";
    }
    return "unknown";
}

} // namespace neri::usb::feedback
