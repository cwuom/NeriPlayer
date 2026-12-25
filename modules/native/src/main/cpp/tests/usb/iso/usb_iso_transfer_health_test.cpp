#include "usb/iso/usb_iso_transfer_health.h"

#include <cassert>
#include <limits>

int main() {
    using neri::usb::kIsoPacketErrorFailureScore;
    using neri::usb::completedIsoPacketBytes;
    using neri::usb::lostIsoMilliseconds;
    using neri::usb::shouldFailForIsoPacketErrors;
    using neri::usb::updateIsoPacketErrorScore;

    int score = updateIsoPacketErrorScore(0, 1);
    assert(score == 1);
    assert(!shouldFailForIsoPacketErrors(score));

    score = updateIsoPacketErrorScore(score, 0);
    assert(score == 0);

    score = updateIsoPacketErrorScore(0, kIsoPacketErrorFailureScore - 1);
    assert(!shouldFailForIsoPacketErrors(score));

    score = updateIsoPacketErrorScore(score, 1);
    assert(shouldFailForIsoPacketErrors(score));

    score = updateIsoPacketErrorScore(kIsoPacketErrorFailureScore, 0);
    assert(score == kIsoPacketErrorFailureScore - 1);

    assert(lostIsoMilliseconds(0, 8000) == 0);
    assert(lostIsoMilliseconds(3, 1000) == 3);
    // 高速下一次 1 ms 的干扰会连坏 8 个包，不能当成断线
    assert(lostIsoMilliseconds(8, 8000) == 1);
    assert(lostIsoMilliseconds(9, 8000) == 2);
    assert(!shouldFailForIsoPacketErrors(updateIsoPacketErrorScore(0, lostIsoMilliseconds(8, 8000))));
    assert(shouldFailForIsoPacketErrors(updateIsoPacketErrorScore(0, lostIsoMilliseconds(64, 8000))));
    assert(lostIsoMilliseconds(std::numeric_limits<int>::max(), 1) == kIsoPacketErrorFailureScore);
    assert(lostIsoMilliseconds(1, 0) == kIsoPacketErrorFailureScore);

    assert(completedIsoPacketBytes(true, 192, 192) == 192);
    assert(completedIsoPacketBytes(true, 192, 96) == 96);
    assert(completedIsoPacketBytes(true, 192, 384) == 192);
    assert(completedIsoPacketBytes(true, 192, 0) == 0);
    assert(completedIsoPacketBytes(false, 192, 192) == 0);
    assert(completedIsoPacketBytes(
        true,
        std::numeric_limits<unsigned int>::max(),
        192U
    ) == 192U);

    return 0;
}
