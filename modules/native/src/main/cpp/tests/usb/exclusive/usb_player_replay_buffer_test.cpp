#include "usb/exclusive/usb_player_replay_buffer.h"
#include "usb/pcm/usb_pcm_pipeline.h"

#include <array>
#include <cassert>
#include <cstdint>

namespace {

void verifiesCancelledTransfersReplayInSubmissionOrder() {
    neri::usb::PlayerReplayBuffer replay;
    const std::array<uint8_t, 4> later { 5, 6, 7, 8 };
    const std::array<uint8_t, 4> earlier { 1, 2, 3, 4 };
    assert(replay.push(2, later.data(), later.size()));
    assert(replay.push(1, earlier.data(), earlier.size()));
    assert(replay.queuedBytes() == 8);

    std::array<uint8_t, 8> output {};
    assert(replay.read(output.data(), output.size()) == output.size());
    const std::array<uint8_t, 8> expected { 1, 2, 3, 4, 5, 6, 7, 8 };
    assert(output == expected);
    assert(replay.queuedBytes() == 0);
}

void verifiesPartialReplayKeepsRemainingBytes() {
    neri::usb::PlayerReplayBuffer replay;
    const std::array<uint8_t, 8> input { 1, 2, 3, 4, 5, 6, 7, 8 };
    assert(replay.push(1, input.data(), input.size()));

    std::array<uint8_t, 4> first {};
    std::array<uint8_t, 4> second {};
    assert(replay.read(first.data(), first.size()) == first.size());
    assert(replay.queuedBytes() == second.size());
    assert(replay.read(second.data(), second.size()) == second.size());
    assert((first == std::array<uint8_t, 4> { 1, 2, 3, 4 }));
    assert((second == std::array<uint8_t, 4> { 5, 6, 7, 8 }));
}

void verifiesDuplicateSequenceIsRejectedWithoutChangingQueue() {
    neri::usb::PlayerReplayBuffer replay;
    const std::array<uint8_t, 4> first { 1, 2, 3, 4 };
    const std::array<uint8_t, 4> duplicate { 5, 6, 7, 8 };
    assert(replay.push(1, first.data(), first.size()));
    assert(!replay.push(1, duplicate.data(), duplicate.size()));
    assert(replay.queuedBytes() == first.size());
}

void verifiesMutedResumeConsumesCancelledPrefixWithoutRescalingReplay() {
    neri::usb::PcmPipeline pipeline;
    const neri::usb::PcmPipelineConfig config {
        { 48000, 2, 2, 16, 4 }, { 48000, 2, 2 }, 250, 768, 6
    };
    assert(pipeline.configure(config, nullptr));
    pipeline.setBitPerfect(true);
    neri::usb::PlayerReplayBuffer replay;
    constexpr size_t frameBytes = 4;
    const std::array<uint8_t, 12> submitted { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12 };
    const std::array<uint8_t, 4> next { 13, 14, 15, 16 };
    for (const float gain : { 0.0f, 0.5f }) {
        // 第一帧已经完成，取消时只保留余下两帧
        assert(replay.push(1, submitted.data() + frameBytes, submitted.size() - frameBytes));
        assert(pipeline.write(next.data(), next.size(), nullptr) == next.size());
        pipeline.setTargetGain(gain);
        pipeline.armTransportStartRamp();
        std::array<uint8_t, 12> output {};
        const size_t prefix = replay.read(output.data(), output.size());
        assert(prefix == 2 * frameBytes);
        const size_t filled = pipeline.fillWithReplay(output.data(), output.size(), prefix, true);
        pipeline.applyTransportStartRamp(output.data(), filled);
        assert(filled == 3 * frameBytes);
        assert(replay.queuedBytes() == 0 && pipeline.queuedFrames() == 0);
        assert(pipeline.snapshot().droppedBytes == 0);
        const std::array<uint8_t, 12> audible { 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16 };
        assert((output == (gain == 0.0f ? std::array<uint8_t, 12> {} : audible)));
    }
    std::array<uint8_t, 4> output {};
    assert(replay.push(2, next.data(), next.size()));
    pipeline.setTargetGain(0.0f);
    const size_t prefix = replay.read(output.data(), output.size());
    assert(pipeline.fillWithReplay(output.data(), output.size(), prefix, true) == frameBytes);
    assert((output == std::array<uint8_t, 4> {}));

    pipeline.setTargetGain(0.5f);
    pipeline.setBitPerfect(false);
    assert(pipeline.configure(config, nullptr));
    assert(replay.push(3, next.data(), next.size()));
    const size_t unmuted = replay.read(output.data(), output.size());
    assert(pipeline.fillWithReplay(output.data(), output.size(), unmuted, true) == frameBytes);
    assert(output == next);
}

} // namespace

int main() {
    verifiesCancelledTransfersReplayInSubmissionOrder();
    verifiesPartialReplayKeepsRemainingBytes();
    verifiesMutedResumeConsumesCancelledPrefixWithoutRescalingReplay();
    verifiesDuplicateSequenceIsRejectedWithoutChangingQueue();
    return 0;
}
