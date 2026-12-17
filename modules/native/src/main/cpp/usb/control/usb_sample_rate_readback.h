#pragma once

namespace neri::usb::control {

enum class SampleRateReadback {
    Verified,
    Settle,
    AcceptUnverified,
    RejectMismatch
};

/**
 * 时钟锁定前设备可能先报旧值，等待后仍不一致时不得按请求值分包
 * 无法回读的设备保留兼容路径，诊断中标注未验证
 */
SampleRateReadback classifySampleRateReadback(int requestedRate, int reportedRate, int attempt);

/** 第 attempt 次回读不一致后再等多久，attempt 从 0 开始 */
int sampleRateSettleDelayMs(int attempt);

} // namespace neri::usb::control
