#include "usb/feedback/usb_explicit_feedback_runtime.h"

#include "usb/feedback/usb_feedback_rate_family.h"

#include <array>
#include <cassert>
#include <cstdint>

namespace {

constexpr int64_t kExpectedReportPeriodNs = 500'000;
constexpr int64_t kSoftMissNs = 32'000'000;

using neri::usb::feedback::ExplicitFeedbackRuntime;
using neri::usb::feedback::ExplicitFeedbackRuntimeConfig;
using neri::usb::feedback::ExplicitFeedbackRuntimeFailure;
using neri::usb::feedback::ExplicitFeedbackRuntimeState;
using neri::usb::feedback::FeedbackInCompletion;
using neri::usb::feedback::FeedbackInCompletionStatus;
using neri::usb::feedback::FeedbackClockFailureReason;
using neri::usb::feedback::FeedbackClockState;
using neri::usb::feedback::FeedbackRawUnit;
using neri::usb::feedback::StreamGatePacketStatus;

constexpr uint64_t q32(uint64_t value) {
    return value << 32U;
}

void configureRuntime(
    ExplicitFeedbackRuntime* runtime,
    uint64_t generation = 7
) {
    assert(runtime != nullptr);
    const bool configured = runtime->configure(ExplicitFeedbackRuntimeConfig {
        generation,
        {
            4,
            16,
            FeedbackRawUnit::FramesPerMicroframe,
            8000,
            8000,
            1,
            1,
            UINT64_C(0xF0000000)
        },
        q32(12),
        kExpectedReportPeriodNs,
        8,
        128,
        1024,
        true,
        false,
        {},
        0
    });
    assert(configured);
}

FeedbackInCompletion completion(
    uint64_t generation,
    uint64_t sequence,
    int64_t receivedAtNs,
    const uint8_t* payload,
    size_t payloadBytes,
    FeedbackInCompletionStatus status = FeedbackInCompletionStatus::Completed
) {
    return FeedbackInCompletion {
        generation,
        0,
        status,
        payload,
        payloadBytes,
        receivedAtNs,
        sequence,
        {}
    };
}

void blocksPlayerUntilFeedbackLocks() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));

    const auto bootstrap = runtime.nextPacket(true);
    assert(bootstrap.status == StreamGatePacketStatus::ZeroBootstrap);
    assert(bootstrap.allZero);

    constexpr std::array<uint8_t, 4> twelveFrames { 0x00, 0x00, 0x0C, 0x00 };
    assert(runtime.onFeedbackInCompletion(completion(
        7,
        1,
        500'000,
        twelveFrames.data(),
        twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7,
        2,
        1'000'000,
        twelveFrames.data(),
        twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7,
        3,
        1'500'000,
        twelveFrames.data(),
        twelveFrames.size()
    )));

    const auto player = runtime.nextPacket(true);
    assert(player.status == StreamGatePacketStatus::PlayerPacket);
    assert(!player.allZero);
    assert(player.packet.frames == 12U);
    const auto snapshot = runtime.snapshot();
    assert(snapshot.feedbackReady);
    assert(snapshot.state == ExplicitFeedbackRuntimeState::Streaming);
    assert(snapshot.validPackets == 3U);
    assert(snapshot.lastRawValue == UINT64_C(0x000C0000));
    assert(snapshot.lastPayloadBytes == 4U);

    runtime.stop();
    const auto stopped = runtime.snapshot();
    assert(stopped.state == ExplicitFeedbackRuntimeState::Stopped);
    assert(stopped.reusableAfterStop);
    runtime.stop();
    assert(runtime.snapshot().reusableAfterStop);
}

void stoppingBeforeFeedbackLockIsNotReusable() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));
    runtime.stop();
    const auto snapshot = runtime.snapshot();
    assert(snapshot.state == ExplicitFeedbackRuntimeState::Stopped);
    assert(!snapshot.reusableAfterStop);
}

void toleratesShortErrorsThenFailsClosed() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));
    for (uint64_t index = 0; index < 7; ++index) {
        assert(runtime.onFeedbackInCompletion(completion(
            7,
            index + 1,
            static_cast<int64_t>((index + 1) * 100'000),
            nullptr,
            0,
            FeedbackInCompletionStatus::PacketError
        )));
    }
    assert(!runtime.onFeedbackInCompletion(completion(
        7,
        8,
        800'000,
        nullptr,
        0,
        FeedbackInCompletionStatus::PacketError
    )));
    const auto snapshot = runtime.snapshot();
    assert(snapshot.terminalFailure);
    assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::TransferFailed);
}

void ignoresStaleGenerationWithoutPoisoningCurrentStream() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime, 12);
    assert(runtime.start(0));
    assert(!runtime.onFeedbackInCompletion(completion(
        11,
        1,
        100'000,
        nullptr,
        0,
        FeedbackInCompletionStatus::StaleGeneration
    )));
    const auto snapshot = runtime.snapshot();
    assert(!snapshot.terminalFailure);
    assert(snapshot.staleCallbacks == 1U);
    assert(snapshot.state == ExplicitFeedbackRuntimeState::Acquiring);
}

void acquireTimeoutFailsClosed() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));
    assert(runtime.tick(249'999'999));
    assert(!runtime.tick(250'000'000));
    const auto snapshot = runtime.snapshot();
    assert(snapshot.terminalFailure);
    assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::FeedbackClock);
    assert(snapshot.gate.clock.state == FeedbackClockState::Failed);
    assert(snapshot.gate.clock.failureReason == FeedbackClockFailureReason::AcquireTimeout);
}

void ignoresShortAndroidCallbackJitterWhileLocked() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));

    constexpr std::array<uint8_t, 4> twelveFrames { 0x00, 0x00, 0x0C, 0x00 };
    assert(runtime.onFeedbackInCompletion(completion(
        7, 1, 500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 2, 1'000'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 3, 1'500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.snapshot().gate.clock.state == FeedbackClockState::Locked);

    assert(runtime.tick(33'499'999));
    assert(runtime.snapshot().gate.clock.state == FeedbackClockState::Locked);
    assert(runtime.tick(33'500'000));
    assert(runtime.snapshot().gate.clock.state == FeedbackClockState::Holdover);
}

void toleratesAndroidSchedulingGapAndRelocks() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));

    constexpr std::array<uint8_t, 4> twelveFrames { 0x00, 0x00, 0x0C, 0x00 };
    assert(runtime.onFeedbackInCompletion(completion(
        7, 1, 500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 2, 1'000'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 3, 1'500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);

    assert(runtime.tick(125'000'000));
    auto snapshot = runtime.snapshot();
    assert(!snapshot.terminalFailure);
    assert(snapshot.gate.clock.state == FeedbackClockState::Holdover);

    assert(runtime.onFeedbackInCompletion(completion(
        7, 4, 125'500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 5, 126'000'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 6, 126'500'000, twelveFrames.data(), twelveFrames.size()
    )));
    snapshot = runtime.snapshot();
    assert(!snapshot.terminalFailure);
    assert(snapshot.gate.clock.state == FeedbackClockState::Locked);
    assert(snapshot.gate.clock.relockCount == 1U);
    constexpr int64_t lastLockedSampleNs = 1'500'000;
    constexpr int64_t relockedAtNs = 126'500'000;
    const uint64_t expectedHoldoverNs = static_cast<uint64_t>(
        relockedAtNs -
            (lastLockedSampleNs + kSoftMissNs)
    );
    assert(snapshot.gate.clock.holdoverTotalNs == expectedHoldoverNs);
}

void reacquiresAfterLongSchedulingGapWithValidFeedback() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));

    constexpr std::array<uint8_t, 4> twelveFrames { 0x00, 0x00, 0x0C, 0x00 };
    assert(runtime.onFeedbackInCompletion(completion(
        7, 1, 500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 2, 1'000'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 3, 1'500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);

    constexpr int64_t resumedAtNs = 2'000'000'000;
    assert(runtime.onFeedbackInCompletion(completion(
        7, 4, resumedAtNs, twelveFrames.data(), twelveFrames.size()
    )));
    auto snapshot = runtime.snapshot();
    assert(!snapshot.terminalFailure);
    assert(snapshot.state == ExplicitFeedbackRuntimeState::Acquiring);
    assert(!snapshot.realPcmReleased);
    assert(snapshot.longGapReacquisitions == 1U);
    const auto bootstrap = runtime.nextPacket(true);
    assert(bootstrap.status == StreamGatePacketStatus::ZeroBootstrap);
    assert(bootstrap.allZero);

    assert(runtime.onFeedbackInCompletion(completion(
        7, 5, resumedAtNs + 500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 6, resumedAtNs + 1'000'000, twelveFrames.data(), twelveFrames.size()
    )));
    snapshot = runtime.snapshot();
    assert(!snapshot.terminalFailure);
    assert(snapshot.gate.clock.state == FeedbackClockState::Locked);
    assert(snapshot.longGapReacquisitions == 1U);
    assert(runtime.nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);
}

void longSchedulingGapWithoutValidFeedbackStillFailsClosed() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));

    constexpr std::array<uint8_t, 4> twelveFrames { 0x00, 0x00, 0x0C, 0x00 };
    assert(runtime.onFeedbackInCompletion(completion(
        7, 1, 500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 2, 1'000'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 3, 1'500'000, twelveFrames.data(), twelveFrames.size()
    )));

    assert(!runtime.onFeedbackInCompletion(completion(
        7, 4, 2'000'000'000, nullptr, 0
    )));
    const auto snapshot = runtime.snapshot();
    assert(snapshot.terminalFailure);
    assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::FeedbackClock);
    assert(snapshot.longGapReacquisitions == 0U);
}

// #U1 回归:复现生产事件循环每 1ms 一次 tick 的节律; 间隙超过原地重获阈值(修复后 282ms)但
// 未到硬保持超时(532ms)时,返回的有效反馈包必须触发原地重获,而不能被周期 tick 先判定
// HoldoverTimeout 拆流; period=500us 时:softMiss=32ms, hardHoldover=500ms, 硬失败=532ms
// 修复前阈值=532ms,此处包在 300ms 返回会走 slew relock 使 longGapReacquisitions 保持 0,断言失败
void reacquiresUnderProductionTickCadenceAfterLongGap() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));

    constexpr std::array<uint8_t, 4> twelveFrames { 0x00, 0x00, 0x0C, 0x00 };
    assert(runtime.onFeedbackInCompletion(completion(
        7, 1, 500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 2, 1'000'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 3, 1'500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);

    // 间隙期间每 1ms 一次 tick,推进到 300ms:> 282ms 重获阈值, < 532ms 硬失败,时钟停在 Holdover
    constexpr int64_t resumedAtNs = 300'000'000;
    for (int64_t nowNs = 2'000'000; nowNs < resumedAtNs; nowNs += 1'000'000) {
        assert(runtime.tick(nowNs));
    }
    auto gapSnapshot = runtime.snapshot();
    assert(!gapSnapshot.terminalFailure);
    assert(gapSnapshot.gate.clock.state == FeedbackClockState::Holdover);
    assert(gapSnapshot.longGapReacquisitions == 0U);

    // 间隙结束返回有效包:间隙 298.5ms >= 282ms 阈值 -> 原地重获而非拆流
    assert(runtime.onFeedbackInCompletion(completion(
        7, 4, resumedAtNs, twelveFrames.data(), twelveFrames.size()
    )));
    auto snapshot = runtime.snapshot();
    assert(!snapshot.terminalFailure);
    assert(snapshot.state == ExplicitFeedbackRuntimeState::Acquiring);
    assert(snapshot.longGapReacquisitions == 1U);
    assert(snapshot.gate.clock.failureReason == FeedbackClockFailureReason::None);
    const auto bootstrap = runtime.nextPacket(true);
    assert(bootstrap.status == StreamGatePacketStatus::ZeroBootstrap);

    // 重获后可正常重新锁定
    assert(runtime.onFeedbackInCompletion(completion(
        7, 5, resumedAtNs + 500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 6, resumedAtNs + 1'000'000, twelveFrames.data(), twelveFrames.size()
    )));
    snapshot = runtime.snapshot();
    assert(!snapshot.terminalFailure);
    assert(snapshot.gate.clock.state == FeedbackClockState::Locked);
    assert(snapshot.longGapReacquisitions == 1U);
    assert(runtime.nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);
}

// 间隙持续超过硬保持超时(532ms)且始终无有效反馈返回:仍按 HoldoverTimeout 失败(修复前后一致)
void productionTickCadenceGapBeyondHardHoldoverStillFailsClosed() {
    ExplicitFeedbackRuntime runtime;
    configureRuntime(&runtime);
    assert(runtime.start(0));

    constexpr std::array<uint8_t, 4> twelveFrames { 0x00, 0x00, 0x0C, 0x00 };
    assert(runtime.onFeedbackInCompletion(completion(
        7, 1, 500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 2, 1'000'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.onFeedbackInCompletion(completion(
        7, 3, 1'500'000, twelveFrames.data(), twelveFrames.size()
    )));
    assert(runtime.nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);

    bool failed = false;
    for (int64_t nowNs = 2'000'000; nowNs <= 600'000'000; nowNs += 1'000'000) {
        if (!runtime.tick(nowNs)) {
            failed = true;
            break;
        }
    }
    assert(failed);
    const auto snapshot = runtime.snapshot();
    assert(snapshot.terminalFailure);
    assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::FeedbackClock);
    assert(snapshot.gate.clock.failureReason == FeedbackClockFailureReason::HoldoverTimeout);
    assert(snapshot.longGapReacquisitions == 0U);
}

constexpr int64_t kCapturePeriodNs = 4'000'000;

void configureImplicitRuntime(ExplicitFeedbackRuntime* runtime) {
    ExplicitFeedbackRuntimeConfig config;
    config.generation = 7;
    config.nominalRateQ32 = q32(6);
    config.expectedReportPeriodNs = kCapturePeriodNs;
    config.frameBytes = 8;
    config.endpointCapacityBytes = 64;
    config.bootstrapPacketLimit = 16'384;
    config.implicitFeedback = true;
    config.implicitMeter = { 8'000, 1, 1 };
    const bool configured = runtime->configure(config);
    assert(configured);
}

FeedbackInCompletion capture(
    int64_t batch,
    uint64_t frames,
    FeedbackInCompletionStatus status = FeedbackInCompletionStatus::Completed
) {
    FeedbackInCompletion result =
        completion(7, static_cast<uint64_t>(batch), batch * kCapturePeriodNs, nullptr, 0, status);
    result.capture = status == FeedbackInCompletionStatus::Completed
        ? neri::usb::feedback::FeedbackCaptureCount { frames, 32, 0 }
        : neri::usb::feedback::FeedbackCaptureCount { 0, 0, 32 };
    return result;
}

/** 返回下一批的序号 */
int64_t lockImplicitRuntime(ExplicitFeedbackRuntime* runtime) {
    configureImplicitRuntime(runtime);
    assert(runtime->start(0));
    int64_t batch = 1;
    while (!runtime->snapshot().feedbackReady) {
        assert(batch < 40);
        assert(runtime->onFeedbackInCompletion(capture(batch++, 192)));
    }
    assert(runtime->nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);
    return batch;
}

void implicitFeedbackWaitsForTheCaptureClock() {
    ExplicitFeedbackRuntime runtime;
    configureImplicitRuntime(&runtime);
    assert(runtime.start(0));
    // 转换器启动期间的空包不算错误，也不能放出音乐
    for (int64_t batch = 1; batch <= 100; ++batch) {
        assert(runtime.onFeedbackInCompletion(capture(batch, 0)));
        assert(runtime.nextPacket(true).status == StreamGatePacketStatus::ZeroBootstrap);
    }
    assert(!runtime.snapshot().feedbackReady);
    for (int64_t batch = 101; batch <= 130; ++batch) {
        assert(runtime.onFeedbackInCompletion(capture(batch, 192)));
    }
    assert(runtime.snapshot().feedbackReady);
    assert(runtime.nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);
}

void implicitFeedbackFailsWhenCaptureNeverStarts() {
    ExplicitFeedbackRuntime runtime;
    configureImplicitRuntime(&runtime);
    assert(runtime.start(0));
    int64_t batch = 1;
    while (runtime.onFeedbackInCompletion(capture(batch, 0))) {
        ++batch;
        assert(batch < 1'000);
    }
    assert(batch * kCapturePeriodNs >= 1'000'000'000);
    const auto snapshot = runtime.snapshot();
    assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::FeedbackClock);
    assert(snapshot.gate.clock.failureReason == FeedbackClockFailureReason::AcquireTimeout);
}

void implicitFeedbackHoldsThroughShortLossThenFails() {
    ExplicitFeedbackRuntime runtime;
    int64_t batch = lockImplicitRuntime(&runtime);
    for (int lost = 0; lost < 20; ++lost) {
        assert(runtime.onFeedbackInCompletion(
            capture(batch++, 0, FeedbackInCompletionStatus::PacketError)
        ));
        assert(runtime.nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);
    }
    for (int index = 0; index < 20; ++index) {
        assert(runtime.onFeedbackInCompletion(capture(batch++, 192)));
    }
    assert(runtime.snapshot().feedbackReady);

    int lost = 0;
    while (runtime.onFeedbackInCompletion(
        capture(batch++, 0, FeedbackInCompletionStatus::PacketError)
    )) {
        assert(++lost < 100);
    }
    assert(runtime.snapshot().terminalFailure);
}

void implicitFeedbackSendsExactlyTheExtraCapturedFrames() {
    ExplicitFeedbackRuntime runtime;
    int64_t batch = lockImplicitRuntime(&runtime);
    assert(runtime.onFeedbackInCompletion(capture(batch++, 195)));
    uint64_t frames = 0;
    for (int packet = 0; packet < 32; ++packet) {
        frames += runtime.nextPacket(true).packet.frames;
    }
    assert(frames >= 194U && frames <= 195U);
}

// 48 kHz 在高速总线上每微帧 6 帧，44.1 kHz 为 5.5125 帧（16.16 格式）
constexpr uint32_t kFrames48k = 0x00060000;
constexpr uint32_t kFrames44k = 0x00058333;

constexpr uint32_t kFrames47k760 = 0x0005F852;
constexpr uint32_t kFrames47k = 0x0005E000;

/** 与实际播放相同，高速总线每秒 8000 个包 */
uint32_t bootstrapLimit(const ExplicitFeedbackRuntimeConfig& config) {
    return neri::usb::feedback::feedbackBootstrapPacketLimit(
        config.expectedReportPeriodNs, config.implicitFeedback, 8'000, 1'024
    );
}

ExplicitFeedbackRuntimeConfig rateCheckedConfig(uint32_t sampleRate) {
    ExplicitFeedbackRuntimeConfig config;
    config.generation = 7;
    config.decodeProfile = {
        4, 16, FeedbackRawUnit::FramesPerMicroframe, 8000, 8000, 1, 1, UINT64_C(0xF0000000)
    };
    config.nominalRateQ32 = q32(sampleRate) / 8'000U;
    config.expectedReportPeriodNs = 1'000'000;
    config.frameBytes = 8;
    config.endpointCapacityBytes = 128;
    config.bootstrapPacketLimit = bootstrapLimit(config);
    config.requestedSampleRate = sampleRate;
    return config;
}

/** 每 1 ms 送一份反馈，返回运行时是否仍在工作 */
bool report(ExplicitFeedbackRuntime* runtime, int64_t* milliseconds, uint32_t raw) {
    ++*milliseconds;
    const std::array<uint8_t, 4> payload {
        static_cast<uint8_t>(raw),
        static_cast<uint8_t>(raw >> 8U),
        static_cast<uint8_t>(raw >> 16U),
        static_cast<uint8_t>(raw >> 24U)
    };
    return runtime->onFeedbackInCompletion(completion(
        7,
        static_cast<uint64_t>(*milliseconds),
        *milliseconds * 1'000'000,
        payload.data(),
        payload.size()
    ));
}

void dacStuckInTheOtherFamilyIsReportedBeforeAnyMusic() {
    struct Case { uint32_t requested; uint32_t raw; uint32_t actual; };
    for (const Case& item : {
        Case { 44'100, kFrames48k, 48'000 },
        Case { 48'000, kFrames44k, 44'100 },
        // 双倍速率与 200 ppm 的晶振误差
        Case { 88'200, 2U * kFrames48k + 157U, 96'000 }
    }) {
        ExplicitFeedbackRuntime runtime;
        const bool configured = runtime.configure(rateCheckedConfig(item.requested));
        assert(configured);
        assert(runtime.start(0));
        int64_t milliseconds = 0;
        while (report(&runtime, &milliseconds, item.raw)) {
            assert(milliseconds < 1'100);
            for (int packet = 0; packet < 8; ++packet) {
                assert(runtime.nextPacket(true).allZero);
            }
        }
        assert(milliseconds >= 1'000);
        const auto snapshot = runtime.snapshot();
        assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::RateMismatch);
        assert(snapshot.mismatchedSampleRate == item.actual);
        assert(!snapshot.realPcmReleased);
    }
}

void dacThatSwitchesItsClockLateStillPlays() {
    ExplicitFeedbackRuntime runtime;
    const bool configured = runtime.configure(rateCheckedConfig(44'100));
    assert(configured);
    assert(runtime.start(0));
    int64_t milliseconds = 0;
    while (milliseconds < 700) {
        assert(report(&runtime, &milliseconds, kFrames48k));
    }
    assert(!runtime.snapshot().feedbackReady);
    while (milliseconds < 710) {
        assert(report(&runtime, &milliseconds, kFrames44k));
    }
    const auto snapshot = runtime.snapshot();
    assert(snapshot.feedbackReady);
    assert(snapshot.mismatchedSampleRate == 0U);
    assert(snapshot.longGapReacquisitions == 0U);
    assert(runtime.nextPacket(true).status == StreamGatePacketStatus::PlayerPacket);
}

/** 按总线节奏过去 1 ms：不送反馈，只排入静音包并检查超时 */
bool silentMillisecond(ExplicitFeedbackRuntime* runtime, int64_t* milliseconds) {
    ++*milliseconds;
    for (int packet = 0; packet < 8; ++packet) {
        if (runtime->nextPacket(true).status != StreamGatePacketStatus::ZeroBootstrap) {
            return false;
        }
    }
    return runtime->tick(*milliseconds * 1'000'000);
}

void feedbackMayPauseWhileTheClockSwitches() {
    for (const int64_t pauseUntil : { 500, 900 }) {
        ExplicitFeedbackRuntime runtime;
        const bool configured = runtime.configure(rateCheckedConfig(44'100));
        assert(configured);
        assert(runtime.start(0));
        int64_t milliseconds = 0;
        while (milliseconds < 100) {
            assert(report(&runtime, &milliseconds, kFrames48k));
        }
        while (milliseconds < pauseUntil) {
            assert(silentMillisecond(&runtime, &milliseconds));
        }
        for (int index = 0; index < 10; ++index) {
            assert(report(&runtime, &milliseconds, kFrames44k));
        }
        assert(runtime.snapshot().feedbackReady);
    }
}

void feedbackThatNeverReturnsIsReportedAsAMismatch() {
    ExplicitFeedbackRuntime runtime;
    const bool configured = runtime.configure(rateCheckedConfig(44'100));
    assert(configured);
    assert(runtime.start(0));
    int64_t milliseconds = 0;
    while (milliseconds < 100) {
        assert(report(&runtime, &milliseconds, kFrames48k));
    }
    while (silentMillisecond(&runtime, &milliseconds)) {
        assert(milliseconds < 1'100);
    }
    const auto snapshot = runtime.snapshot();
    assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::RateMismatch);
    assert(snapshot.mismatchedSampleRate == 48'000U);
}

void jitterDoesNotExtendTheWaitForTheClock() {
    ExplicitFeedbackRuntime runtime;
    const bool configured = runtime.configure(rateCheckedConfig(44'100));
    assert(configured);
    assert(runtime.start(0));
    int64_t milliseconds = 0;
    while (milliseconds < 3) {
        assert(report(&runtime, &milliseconds, kFrames48k));
    }
    constexpr std::array<uint32_t, 4> jitter { kFrames48k, kFrames48k, kFrames47k, kFrames47k };
    size_t index = 0;
    while (report(&runtime, &milliseconds, jitter[index++ % jitter.size()])) {
        assert(milliseconds < 1'100);
    }
    const auto snapshot = runtime.snapshot();
    assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::RateMismatch);
    assert(snapshot.mismatchedSampleRate == 48'000U);
}

void ratesPassedDuringTheSwitchDoNotLock() {
    ExplicitFeedbackRuntime runtime;
    const bool configured = runtime.configure(rateCheckedConfig(44'100));
    assert(configured);
    assert(runtime.start(0));
    int64_t milliseconds = 0;
    while (milliseconds < 100) {
        assert(report(&runtime, &milliseconds, kFrames48k));
    }
    while (milliseconds < 200) {
        assert(report(&runtime, &milliseconds, kFrames47k760));
        assert(!runtime.snapshot().feedbackReady);
        assert(runtime.nextPacket(true).allZero);
    }
    while (milliseconds < 210) {
        assert(report(&runtime, &milliseconds, kFrames44k));
    }
    assert(runtime.snapshot().feedbackReady);

    // 停在这样的速率上时同样按截止时间结束
    ExplicitFeedbackRuntime stuck;
    const bool stuckConfigured = stuck.configure(rateCheckedConfig(44'100));
    assert(stuckConfigured);
    assert(stuck.start(0));
    milliseconds = 0;
    while (milliseconds < 100) {
        assert(report(&stuck, &milliseconds, kFrames48k));
    }
    while (report(&stuck, &milliseconds, kFrames47k760)) {
        assert(milliseconds < 1'100);
    }
    assert(stuck.snapshot().failure == ExplicitFeedbackRuntimeFailure::RateMismatch);
}

void firstReportsAtTheRequestedRateDoNotHideTheMismatch() {
    for (int64_t requestedReports = 1; requestedReports <= 2; ++requestedReports) {
        ExplicitFeedbackRuntime runtime;
        const bool configured = runtime.configure(rateCheckedConfig(44'100));
        assert(configured);
        assert(runtime.start(0));
        int64_t milliseconds = 0;
        while (milliseconds < requestedReports) {
            assert(report(&runtime, &milliseconds, kFrames44k));
        }
        while (report(&runtime, &milliseconds, kFrames48k)) {
            assert(!runtime.snapshot().feedbackReady);
            assert(milliseconds < 1'100);
        }
        assert(runtime.snapshot().failure == ExplicitFeedbackRuntimeFailure::RateMismatch);
    }
}

void otherLargeDeviationsStillLock() {
    ExplicitFeedbackRuntime runtime;
    const bool configured = runtime.configure(rateCheckedConfig(48'000));
    assert(configured);
    assert(runtime.start(0));
    int64_t milliseconds = 0;
    // 偏低 5%，不属于任何常见采样率，可能是 DAC 在调整缓冲
    while (milliseconds < 10) {
        assert(report(&runtime, &milliseconds, kFrames48k / 100U * 95U));
    }
    assert(runtime.snapshot().feedbackReady);
}

void implicitFeedbackReportsTheCaptureFamily() {
    ExplicitFeedbackRuntime runtime;
    ExplicitFeedbackRuntimeConfig config = rateCheckedConfig(44'100);
    config.expectedReportPeriodNs = kCapturePeriodNs;
    config.implicitFeedback = true;
    config.implicitMeter = { 8'000, 1, 1 };
    const bool configured = runtime.configure(config);
    assert(configured);
    assert(runtime.start(0));
    int64_t batch = 1;
    while (runtime.onFeedbackInCompletion(capture(batch, 192))) {
        assert(++batch < 320);
    }
    const auto snapshot = runtime.snapshot();
    assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::RateMismatch);
    assert(snapshot.mismatchedSampleRate == 48'000U);
    assert(!snapshot.realPcmReleased);
}

void measuringAgainStillLeavesTimeToLock() {
    // 录音端启动较慢，首次稳定的估计出现在获取期限末尾；偏低约 5%，不属于任何一族
    constexpr uint64_t kUnusualFrames = 182;
    constexpr uint64_t kPacketsInFlight = 1'280;
    ExplicitFeedbackRuntime runtime;
    ExplicitFeedbackRuntimeConfig config = rateCheckedConfig(48'000);
    config.expectedReportPeriodNs = kCapturePeriodNs;
    config.implicitFeedback = true;
    config.implicitMeter = { 8'000, 1, 1 };
    config.bootstrapPacketLimit = bootstrapLimit(config);
    const bool configured = runtime.configure(config);
    assert(configured);
    assert(runtime.start(0));
    for (uint64_t packet = 0; packet < kPacketsInFlight; ++packet) {
        runtime.nextPacket(true);
    }
    int64_t batch = 1;
    while (!runtime.snapshot().feedbackReady) {
        assert(batch < 300);
        for (int packet = 0; packet < 32; ++packet) {
            runtime.nextPacket(true);
        }
        assert(runtime.onFeedbackInCompletion(capture(batch, batch <= 220 ? 0U : kUnusualFrames)));
        ++batch;
    }

    // 在途的包按标称速率多发了约 5%，锁定后要少发同样多的帧，DAC 的缓冲才不会偏移
    uint64_t frames = 0;
    for (uint64_t packet = 0; packet < kPacketsInFlight; ++packet) {
        frames += runtime.nextPacket(true).packet.frames;
    }
    const uint64_t played = kPacketsInFlight * kUnusualFrames / 32U;
    const uint64_t surplus = kPacketsInFlight * 6U - played;
    assert(frames < played - surplus * 3U / 4U);
}

/** 返回锁定所用的批数；每批 8 ms、64 个包，同时按总线节奏排入播放包 */
int64_t batchesUntilLock(uint32_t sampleRate, uint32_t earlierRate, int64_t switchAfterBatch) {
    constexpr int64_t kBatchNs = 8'000'000;
    ExplicitFeedbackRuntime runtime;
    ExplicitFeedbackRuntimeConfig config = rateCheckedConfig(sampleRate);
    config.expectedReportPeriodNs = kBatchNs;
    config.implicitFeedback = true;
    config.implicitMeter = { 8'000, 1, 1 };
    config.bootstrapPacketLimit = bootstrapLimit(config);
    const bool configured = runtime.configure(config);
    assert(configured);
    assert(runtime.start(0));
    uint64_t scaledFrames = 0;
    for (int64_t batch = 1; batch <= 120; ++batch) {
        for (int packet = 0; packet < 64; ++packet) {
            runtime.nextPacket(true);
        }
        // 每批的帧数按累计值取整，与录音端实际送来的一样
        const uint64_t before = scaledFrames / 1'000U;
        scaledFrames += 8U * (batch <= switchAfterBatch ? earlierRate : sampleRate);
        FeedbackInCompletion result = completion(
            7, static_cast<uint64_t>(batch), batch * kBatchNs, nullptr, 0
        );
        result.capture = { scaledFrames / 1'000U - before, 64, 0 };
        if (!runtime.onFeedbackInCompletion(result)) {
            return -1;
        }
        const auto snapshot = runtime.snapshot();
        if (snapshot.feedbackReady) {
            // 锁定在新旧速率之间说明窗口里还有切换前的数据
            assert(neri::usb::feedback::ratesMatch(
                snapshot.gate.scheduler.rateQ32, config.nominalRateQ32
            ));
            return batch;
        }
    }
    return -1;
}

void implicitFeedbackFindsAMismatchThatStartsLate() {
    // 起播后的前几批仍是请求的采样率，之后一直停在另一族
    for (int64_t earlierBatches = 1; earlierBatches <= 6; ++earlierBatches) {
        ExplicitFeedbackRuntime runtime;
        ExplicitFeedbackRuntimeConfig config = rateCheckedConfig(48'000);
        config.expectedReportPeriodNs = kCapturePeriodNs;
        config.implicitFeedback = true;
        config.implicitMeter = { 8'000, 1, 1 };
        const bool configured = runtime.configure(config);
        assert(configured);
        assert(runtime.start(0));
        int64_t batch = 1;
        while (runtime.onFeedbackInCompletion(capture(
            batch, batch <= earlierBatches ? 192U : 176U + (batch % 5 < 2 ? 1U : 0U)
        ))) {
            assert(!runtime.snapshot().feedbackReady);
            assert(++batch < 320);
        }
        const auto snapshot = runtime.snapshot();
        assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::RateMismatch);
        assert(snapshot.mismatchedSampleRate == 44'100U);
    }
}

void implicitFeedbackLocksAfterAClockSwitchAtAnyTime() {
    for (int64_t batch = 0; batch <= 60; ++batch) {
        const int64_t upwards = batchesUntilLock(48'000, 44'100, batch);
        const int64_t downwards = batchesUntilLock(44'100, 48'000, batch);
        assert(upwards > batch && upwards <= batch + 30);
        assert(downwards > batch && downwards <= batch + 30);
    }
}

void silentPacketsLastUntilTheAcquireTimeout() {
    // 全速设备的录音间隔为 8 ms 时，每批 64 ms，获取超时约 4 秒
    constexpr int64_t kSlowBatchNs = 64'000'000;
    ExplicitFeedbackRuntime runtime;
    ExplicitFeedbackRuntimeConfig config;
    config.generation = 7;
    config.nominalRateQ32 = q32(48);
    config.expectedReportPeriodNs = kSlowBatchNs;
    config.frameBytes = 4;
    config.endpointCapacityBytes = 256;
    config.implicitFeedback = true;
    config.implicitMeter = { 1'000, 8, 1 };
    config.bootstrapPacketLimit = neri::usb::feedback::feedbackBootstrapPacketLimit(
        kSlowBatchNs, true, 1'000, 320
    );
    const bool configured = runtime.configure(config);
    assert(configured);
    assert(runtime.start(0));
    for (int64_t batch = 1; batch <= 60; ++batch) {
        for (int packet = 0; packet < 64; ++packet) {
            assert(runtime.nextPacket(true).packet.status ==
                neri::usb::feedback::FeedbackMathStatus::Ok);
        }
        FeedbackInCompletion result = completion(
            7, static_cast<uint64_t>(batch), batch * kSlowBatchNs, nullptr, 0
        );
        result.capture = { batch <= 50 ? 0U : 3'072U, 8, 0 };
        assert(runtime.onFeedbackInCompletion(result));
    }
    assert(runtime.snapshot().feedbackReady);
}

} // namespace

int main() {
    blocksPlayerUntilFeedbackLocks();
    stoppingBeforeFeedbackLockIsNotReusable();
    toleratesShortErrorsThenFailsClosed();
    ignoresStaleGenerationWithoutPoisoningCurrentStream();
    acquireTimeoutFailsClosed();
    ignoresShortAndroidCallbackJitterWhileLocked();
    toleratesAndroidSchedulingGapAndRelocks();
    reacquiresAfterLongSchedulingGapWithValidFeedback();
    longSchedulingGapWithoutValidFeedbackStillFailsClosed();
    reacquiresUnderProductionTickCadenceAfterLongGap();
    productionTickCadenceGapBeyondHardHoldoverStillFailsClosed();
    implicitFeedbackWaitsForTheCaptureClock();
    implicitFeedbackFailsWhenCaptureNeverStarts();
    implicitFeedbackHoldsThroughShortLossThenFails();
    implicitFeedbackSendsExactlyTheExtraCapturedFrames();
    dacStuckInTheOtherFamilyIsReportedBeforeAnyMusic();
    dacThatSwitchesItsClockLateStillPlays();
    feedbackMayPauseWhileTheClockSwitches();
    feedbackThatNeverReturnsIsReportedAsAMismatch();
    jitterDoesNotExtendTheWaitForTheClock();
    ratesPassedDuringTheSwitchDoNotLock();
    firstReportsAtTheRequestedRateDoNotHideTheMismatch();
    otherLargeDeviationsStillLock();
    implicitFeedbackReportsTheCaptureFamily();
    implicitFeedbackFindsAMismatchThatStartsLate();
    measuringAgainStillLeavesTimeToLock();
    implicitFeedbackLocksAfterAClockSwitchAtAnyTime();
    silentPacketsLastUntilTheAcquireTimeout();
    return 0;
}
