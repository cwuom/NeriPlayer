#pragma once

#include <algorithm>
#include <cstdint>

namespace neri::usb {

// 按丢失的毫秒数计分：高速下 1 ms 有 8 个包，逐包计分时一次 1 ms 的干扰就会断开重连
constexpr int kIsoPacketErrorFailureScore = 8;

inline int lostIsoMilliseconds(int failedPacketCount, int intervalsPerSecond) {
    if (failedPacketCount <= 0) return 0;
    const int64_t intervals = std::max(1, intervalsPerSecond);
    const int64_t lost = (static_cast<int64_t>(failedPacketCount) * 1000 + intervals - 1) / intervals;
    return static_cast<int>(std::min<int64_t>(lost, kIsoPacketErrorFailureScore));
}

inline int updateIsoPacketErrorScore(
    int currentScore,
    int lostMilliseconds
) {
    if (lostMilliseconds <= 0) {
        return std::max(0, currentScore - 1);
    }
    return std::min(
        kIsoPacketErrorFailureScore,
        currentScore + lostMilliseconds
    );
}

inline bool shouldFailForIsoPacketErrors(int errorScore) {
    return errorScore >= kIsoPacketErrorFailureScore;
}

inline unsigned int completedIsoPacketBytes(
    bool packetCompleted,
    unsigned int requestedLength,
    unsigned int actualLength
) {
    if (!packetCompleted || requestedLength == 0 || actualLength == 0) {
        return 0;
    }
    return std::min(requestedLength, actualLength);
}

} // namespace neri::usb
