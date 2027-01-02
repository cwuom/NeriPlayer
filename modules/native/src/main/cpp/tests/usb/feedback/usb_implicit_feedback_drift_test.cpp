#include "usb/feedback/usb_explicit_feedback_runtime.h"
#include "usb/feedback/usb_feedback_packet_scheduler.h"
#include "usb/feedback/usb_feedback_rate_math.h"

#include <algorithm>
#include <cassert>
#include <cstdint>
#include <deque>
#include <limits>
#include <random>

namespace {

using namespace neri::usb::feedback;

constexpr uint32_t kFrameBytes = 8;
constexpr uint32_t kPlaybackTransfers = 16;
constexpr uint64_t kGeneration = 3;

struct Scenario {
    uint32_t sampleRate = 48'000;
    uint32_t busUnitsPerSecond = 8'000;
    uint32_t captureIntervalUnits = 1;
    uint32_t playbackIntervalUnits = 1;
    uint32_t packetsPerTransfer = 32;
    double clockErrorPpm = 0.0;
    uint32_t seconds = 20;
    double lostCaptureRatio = 0.0;
    /** 事件线程被占用时，积压的录音回调会一次处理完，之后才补播放包 */
    uint32_t captureBatchesPerWakeup = 1;
    /** 整批录音失败的概率 */
    double failedBatchRatio = 0.0;
};

struct LevelRange {
    double minimum = std::numeric_limits<double>::max();
    double maximum = std::numeric_limits<double>::lowest();

    void add(double level) {
        minimum = std::min(minimum, level);
        maximum = std::max(maximum, level);
    }

    [[nodiscard]] double width() const { return maximum - minimum; }
};

/** 设备自己的晶振：录音产出与播放消耗都按它计算 */
class DeviceClock {
public:
    explicit DeviceClock(const Scenario& scenario) :
        framesPerUnit_(
            static_cast<double>(scenario.sampleRate) / scenario.busUnitsPerSecond *
            (1.0 + scenario.clockErrorPpm / 1'000'000.0)
        ) {
    }

    [[nodiscard]] double framesAt(uint64_t unit) const {
        return framesPerUnit_ * static_cast<double>(unit);
    }

    [[nodiscard]] uint64_t wholeFramesAt(uint64_t unit) const {
        return static_cast<uint64_t>(framesAt(unit));
    }

private:
    double framesPerUnit_;
};

FeedbackRateQ32 nominalRate(const Scenario& scenario) {
    FeedbackRateQ32 rate = 0;
    const FeedbackMathStatus status = makeFeedbackRateQ32(
        scenario.sampleRate,
        scenario.busUnitsPerSecond / scenario.playbackIntervalUnits,
        &rate
    );
    assert(status == FeedbackMathStatus::Ok);
    return rate;
}

ExplicitFeedbackRuntimeConfig runtimeConfig(const Scenario& scenario) {
    ExplicitFeedbackRuntimeConfig config;
    config.generation = kGeneration;
    config.nominalRateQ32 = nominalRate(scenario);
    config.expectedReportPeriodNs = INT64_C(1'000'000'000) * scenario.packetsPerTransfer *
        scenario.captureIntervalUnits / scenario.busUnitsPerSecond;
    config.frameBytes = kFrameBytes;
    config.endpointCapacityBytes =
        (static_cast<uint32_t>(config.nominalRateQ32 >> 32U) + 2U) * kFrameBytes;
    config.bootstrapPacketLimit = scenario.busUnitsPerSecond * 2U;
    config.implicitFeedback = true;
    config.implicitMeter = {
        scenario.busUnitsPerSecond,
        scenario.captureIntervalUnits,
        scenario.playbackIntervalUnits
    };
    return config;
}

/** 返回锁定 2 秒之后 DAC 缓冲水位的波动范围，单位为帧 */
LevelRange simulateImplicit(const Scenario& scenario) {
    ExplicitFeedbackRuntime runtime;
    assert(runtime.configure(runtimeConfig(scenario)));
    assert(runtime.start(0));

    const DeviceClock clock(scenario);
    std::mt19937 random(324508639U);
    std::uniform_real_distribution<double> chance(0.0, 1.0);
    std::uniform_int_distribution<int> delay(0, 3);

    std::deque<uint32_t> queue;
    const auto refill = [&](uint32_t packets) {
        for (uint32_t index = 0; index < packets; ++index) {
            const StreamGatePacket packet = runtime.nextPacket(true);
            assert(packet.packet.status == FeedbackMathStatus::Ok);
            queue.push_back(packet.packet.frames);
        }
    };
    refill(kPlaybackTransfers * scenario.packetsPerTransfer);

    FeedbackCaptureCount capture;
    std::deque<FeedbackCaptureCount> pendingCapture;
    uint64_t sequence = 0;
    uint32_t pendingRefill = 0;
    uint64_t played = 0;
    int captureDelay = 0;
    int refillDelay = 0;
    LevelRange range;
    const uint64_t totalUnits = static_cast<uint64_t>(scenario.seconds) * scenario.busUnitsPerSecond;
    for (uint64_t unit = 0; unit < totalUnits; ++unit) {
        const auto nowNs = static_cast<int64_t>(unit * UINT64_C(1'000'000'000) / scenario.busUnitsPerSecond);
        if (unit % scenario.playbackIntervalUnits == 0) {
            assert(!queue.empty());
            played += queue.front();
            queue.pop_front();
            ++pendingRefill;
        }
        if ((unit + 1) % scenario.captureIntervalUnits == 0) {
            if (chance(random) < scenario.lostCaptureRatio) {
                ++capture.lostPackets;
            } else {
                capture.frames += clock.wholeFramesAt(unit + 1) -
                    clock.wholeFramesAt(unit + 1 - scenario.captureIntervalUnits);
                ++capture.measuredPackets;
            }
            if (capture.measuredPackets + capture.lostPackets == scenario.packetsPerTransfer) {
                pendingCapture.push_back(capture);
                capture = {};
                captureDelay = delay(random);
            }
        }
        bool captureHandled = false;
        // 两个方向的回调各自晚到几个间隔，模拟事件线程的调度抖动
        if (pendingCapture.size() >= scenario.captureBatchesPerWakeup && captureDelay-- <= 0) {
            int64_t callbackOffsetNs = 0;
            while (!pendingCapture.empty()) {
                FeedbackInCompletion completion;
                completion.generation = kGeneration;
                completion.status = FeedbackInCompletionStatus::Completed;
                completion.receivedAtNs = nowNs + callbackOffsetNs;
                callbackOffsetNs += 1'000;
                completion.sequence = ++sequence;
                completion.capture = pendingCapture.front();
                if (scenario.failedBatchRatio > 0.0 && chance(random) < scenario.failedBatchRatio) {
                    completion.status = FeedbackInCompletionStatus::PacketError;
                    completion.capture = { 0, 0, scenario.packetsPerTransfer };
                }
                pendingCapture.pop_front();
                assert(runtime.onFeedbackInCompletion(completion));
            }
            captureHandled = true;
        }
        if (scenario.captureBatchesPerWakeup > 1) {
            if (captureHandled) {
                refill(pendingRefill);
                pendingRefill = 0;
            }
        } else if (pendingRefill >= scenario.packetsPerTransfer && refillDelay-- <= 0) {
            refill(scenario.packetsPerTransfer);
            pendingRefill -= scenario.packetsPerTransfer;
            refillDelay = delay(random);
        }
        if (unit % scenario.busUnitsPerSecond == 0) {
            assert(runtime.tick(nowNs));
        }
        if (unit >= static_cast<uint64_t>(scenario.busUnitsPerSecond) * 2U &&
            (unit + 1) % scenario.playbackIntervalUnits == 0) {
            range.add(static_cast<double>(played) - clock.framesAt(unit + 1));
        }
    }
    const ExplicitFeedbackRuntimeSnapshot snapshot = runtime.snapshot();
    assert(snapshot.feedbackReady);
    assert(snapshot.realPcmReleased);
    assert(snapshot.failure == ExplicitFeedbackRuntimeFailure::None);
    return range;
}

/** 对照组：不看录音端，只按标称速率发包 */
LevelRange simulateNominal(const Scenario& scenario) {
    FeedbackPacketScheduler scheduler;
    const FeedbackRateQ32 rate = nominalRate(scenario);
    assert(scheduler.configure(
        rate,
        kFrameBytes,
        (static_cast<uint32_t>(rate >> 32U) + 2U) * kFrameBytes
    ) == FeedbackMathStatus::Ok);
    const DeviceClock clock(scenario);
    uint64_t played = 0;
    LevelRange range;
    const uint64_t packets = static_cast<uint64_t>(scenario.seconds) *
        scenario.busUnitsPerSecond / scenario.playbackIntervalUnits;
    for (uint64_t packet = 0; packet < packets; ++packet) {
        played += scheduler.next().frames;
        range.add(static_cast<double>(played) -
            clock.framesAt((packet + 1) * scenario.playbackIntervalUnits));
    }
    return range;
}

void assertBounded(const Scenario& scenario, double maximumFrames) {
    const LevelRange range = simulateImplicit(scenario);
    assert(range.width() <= maximumFrames);
}

void fullSpeedStaysLevelForTenMinutes() {
    Scenario scenario;
    scenario.sampleRate = 44'100;
    scenario.busUnitsPerSecond = 1'000;
    scenario.packetsPerTransfer = 8;
    scenario.clockErrorPpm = 100.0;
    scenario.seconds = 600;
    assertBounded(scenario, 3.0);
    // 同样的偏差按标称速率播放十分钟，水位会偏移约 2600 帧，DAC 的缓冲早已跑空或溢出
    assert(simulateNominal(scenario).width() > 2'500.0);
}

void highSpeedStaysLevelAcrossRatesAndClockErrors() {
    for (const uint32_t sampleRate : { 44'100U, 48'000U, 96'000U, 192'000U, 384'000U }) {
        for (const double ppm : { -500.0, 0.0, 250.0 }) {
            Scenario scenario;
            scenario.sampleRate = sampleRate;
            scenario.clockErrorPpm = ppm;
            scenario.seconds = 5;
            assertBounded(scenario, 3.0);
        }
    }
}

void differentServiceIntervalsStayLevel() {
    Scenario slowCapture;
    slowCapture.captureIntervalUnits = 8;
    slowCapture.packetsPerTransfer = 8;
    slowCapture.clockErrorPpm = -120.0;
    assertBounded(slowCapture, 3.0);

    Scenario slowPlayback;
    slowPlayback.playbackIntervalUnits = 8;
    slowPlayback.packetsPerTransfer = 8;
    slowPlayback.clockErrorPpm = 120.0;
    assertBounded(slowPlayback, 3.0);
}

void lostCapturePacketsDoNotBecomeDrift() {
    Scenario scenario;
    scenario.clockErrorPpm = 80.0;
    scenario.lostCaptureRatio = 0.01;
    scenario.seconds = 40;
    // 丢失的包只能按平均速率估算，允许多出几帧
    assertBounded(scenario, 8.0);
}

void queuedCaptureCallbacksDoNotBecomeDrift() {
    Scenario scenario;
    // 这个偏差恰好让速率估计的起伏与四批一组的节奏同步，误差会一直朝一个方向累积
    scenario.sampleRate = 88'200;
    scenario.busUnitsPerSecond = 1'000;
    scenario.packetsPerTransfer = 8;
    scenario.clockErrorPpm = 354.30839;
    scenario.seconds = 1'200;
    scenario.captureBatchesPerWakeup = 4;
    assertBounded(scenario, 3.0);
}

void failedCaptureBatchesDoNotBecomeDrift() {
    Scenario scenario;
    scenario.sampleRate = 88'200;
    scenario.busUnitsPerSecond = 1'000;
    scenario.packetsPerTransfer = 8;
    scenario.clockErrorPpm = -200.0;
    scenario.seconds = 200;
    scenario.failedBatchRatio = 0.2;
    // 丢失的帧数无从得知，只允许随机起伏；漏算这些批次的时长时，偏差会超过 250 帧
    assertBounded(scenario, 180.0);
}

} // namespace

int main() {
    failedCaptureBatchesDoNotBecomeDrift();
    fullSpeedStaysLevelForTenMinutes();
    highSpeedStaysLevelAcrossRatesAndClockErrors();
    differentServiceIntervalsStayLevel();
    lostCapturePacketsDoNotBecomeDrift();
    queuedCaptureCallbacksDoNotBecomeDrift();
    return 0;
}
