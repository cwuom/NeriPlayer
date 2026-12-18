#include "usb/control/usb_feature_unit.h"
#include "usb/control/usb_hardware_volume.h"

#include <array>
#include <cassert>
#include <cstdint>
#include <limits>

namespace {

using neri::usb::control::hardwareVolumeForFraction;
using neri::usb::control::muteRestoreValue;
using neri::usb::control::quantizeVolumeToResolution;
using neri::usb::control::FeatureUnitVolume;
using neri::usb::control::selectHardwareVolumeControls;

FeatureUnitVolume channelVolume(int unit, int channel) {
    return { { unit, channel, neri::usb::control::kFeatureUnitVolumeSelector }, -12800, 0 };
}

void rejectsAnIncompleteStereoUnit() {
    const auto left = channelVolume(1, 1);
    const auto right = channelVolume(1, 2);
    const auto master = channelVolume(2, 0);
    assert(selectHardwareVolumeControls({left}).empty());
    assert(selectHardwareVolumeControls({right}).empty());
    assert(selectHardwareVolumeControls({left, left}).empty());
    const auto selected = selectHardwareVolumeControls({left, master});
    assert(selected.size() == 1 && selected.front().control.unitId == 2);
    assert(selectHardwareVolumeControls({right, left, master}).size() == 2);
    assert(selectHardwareVolumeControls({left}, 1).size() == 1);
    assert(selectHardwareVolumeControls({left, right}, 6).empty());
    assert(selectHardwareVolumeControls({left, channelVolume(1, 3)}, 2).empty());
    assert(selectHardwareVolumeControls({master}, 6).size() == 1);
    using neri::usb::control::isFixedVolumeDevice;
    assert(isFixedVolumeDevice({}, 0));
    assert(!isFixedVolumeDevice({}, 1));
    assert(!isFixedVolumeDevice({left}, 2));
    assert(!isFixedVolumeDevice({left}, 1));
    auto narrow = left;
    narrow.minimum = -256;
    assert(isFixedVolumeDevice({narrow}, 1));
}

void failedDefaultsCannotConfirmUnityOrLeakSamples() {
    using neri::usb::control::HardwareVolume;
    using neri::usb::control::HardwareVolumeMode;
    HardwareVolume state;
    const auto left = channelVolume(1, 1);
    const auto right = channelVolume(1, 2);
    const auto volume = [](const auto&, int16_t) { return 2; };
    const auto mute = [](const auto&, bool) { return 1; };
    // 两个音量都写入成功，仍有一个声道没有确认解除静音
    assert(state.initialize(4, 1, {left, right}, 2).empty());
    assert(state.mode() == HardwareVolumeMode::Reconnect);
    assert(!state.apply(1.0f, {left, right}, {}, volume, mute));
    uint8_t sample = 42;
    state.silenceIfNeeded(&sample, 1);
    assert(sample == 0);
    assert(state.initialize(2, 0, {left}, 2).empty());
    assert(state.mode() == HardwareVolumeMode::Reconnect);
    assert(state.initialize(1, 0, {left}, 2).empty());
    assert(state.mode() == HardwareVolumeMode::Reconnect);
    const auto selected = state.initialize(4, 2, {left, right}, 2);
    assert(state.mode() == HardwareVolumeMode::Adjustable);
    assert(selected.size() == 2);
    assert(state.apply(1.0f, selected, {}, volume, mute));
    sample = 42;
    state.silenceIfNeeded(&sample, 1);
    assert(sample == 42);
    assert(state.initialize(1, 0, {}, 2).empty());
    assert(state.mode() == HardwareVolumeMode::Reconnect);
    assert(state.initialize(0, 0, {}, 2).empty());
    assert(state.mode() == HardwareVolumeMode::Fixed);
}

void checksEveryControlAndReplaysTheWholeRequestAfterFailure() {
    using neri::usb::control::FeatureUnitControl;
    using neri::usb::control::HardwareVolume;
    const std::vector<FeatureUnitVolume> volumes{channelVolume(1, 1), channelVolume(1, 2)};
    const std::vector<FeatureUnitControl> mutes{{1, 1, 1}, {1, 2, 1}};
    for (const int error : {-4, -7, 0, 1}) {
        for (int failure = 1; failure <= 4; ++failure) {
            if (failure > 2 && error == 1) continue;
            HardwareVolume state;
            assert(state.initialize(4, 2, volumes, 2).size() == 2);
            int writes = 0;
            const auto volume = [&](const auto&, int16_t) { return ++writes == failure ? error : 2; };
            const auto mute = [&](const auto&, bool) { return ++writes == failure ? error : 1; };
            assert(!state.apply(0.0f, volumes, mutes, volume, mute));
            assert(writes == failure);
            std::array<uint8_t, 4> queued{3, 4, 5, 6};
            state.silenceIfNeeded(queued.data(), queued.size());
            for (const auto sample : queued) assert(sample == 0);
            // 即使请求回到原来的音量，部分成功的声道和静音开关也必须全部重写
            assert(state.apply(1.0f, volumes, mutes, volume, mute));
            assert(writes == failure + 4);
            assert(state.apply(1.0f, volumes, mutes, volume, mute));
            assert(writes == failure + 4);
            queued.fill(3);
            state.silenceIfNeeded(queued.data(), queued.size());
            for (const auto sample : queued) assert(sample == 3);
        }
    }
}

void zeroGainStillSilencesADeviceWithoutMuteControls() {
    neri::usb::control::HardwareVolume state;
    const std::vector<FeatureUnitVolume> volumes{channelVolume(1, 0)};
    const auto volume = [](const auto&, int16_t) { return 2; };
    const auto mute = [](const auto&, bool) { return 1; };
    uint8_t sample = 42;
    assert(state.initialize(1, 0, volumes, 2).size() == 1);
    assert(state.apply(0.0f, volumes, {}, volume, mute));
    state.silenceIfNeeded(&sample, 1);
    assert(sample == 0);
    assert(state.apply(0.3f, volumes, {}, volume, mute));
    sample = 42;
    state.silenceIfNeeded(&sample, 1);
    assert(sample == 42);
    assert(!state.apply(std::numeric_limits<float>::quiet_NaN(), volumes, {}, volume, mute));
    state.silenceIfNeeded(&sample, 1);
    assert(sample == 0);
}

void restoresUnmutedOriginalAfterVolumeMute() {
    // 原本未静音：音量键拉到 0 补上的静音必须在关闭时撤销
    assert(muteRestoreValue(true, 0) == 0);
}

void restoresMutedOriginal() {
    assert(muteRestoreValue(true, 1) == 1);
    assert(muteRestoreValue(true, 0xFF) == 1);
}

void restoresUnknownOriginalAsUnmuted() {
    assert(muteRestoreValue(false, 1) == 0);
    assert(muteRestoreValue(false, 0) == 0);
}

void quantizesHardwareVolumeToDeviceSteps() {
    // -127.5 dB 起步、1 dB 一档：0 dB 不在步进上
    constexpr int16_t minimum = -127 * 256 - 128;
    constexpr int16_t maximum = 6 * 256;
    constexpr uint16_t resolution = 256;
    // 取不高于 0 dB 的那一档，比特完美时不放大
    assert(hardwareVolumeForFraction(1.0f, minimum, maximum, resolution) == -128);
    // 一半音量是 -12.04 dB，落到 -12.5 dB
    assert(hardwareVolumeForFraction(0.5f, minimum, maximum, resolution) == -12 * 256 - 128);
    assert(hardwareVolumeForFraction(0.0f, minimum, maximum, resolution) == minimum);
    for (int percent = 1; percent < 100; ++percent) {
        const float fraction = static_cast<float>(percent) / 100.0f;
        const int value = hardwareVolumeForFraction(fraction, minimum, maximum, resolution);
        assert((value - minimum) % resolution == 0);
        assert(value <= hardwareVolumeForFraction(fraction, minimum, maximum));
    }
}

void keepsRequestedVolumeWithoutUsableResolution() {
    assert(quantizeVolumeToResolution(-3083, -12800, 0, 1) == -3083);
    assert(quantizeVolumeToResolution(-3083, -12800, 0, 0) == -3083);
    assert(quantizeVolumeToResolution(-3083, -12800, 0, 20000) == -3083);
    assert(quantizeVolumeToResolution(-3083, -32768, 32767, 0x8000) == -3083);
    assert(quantizeVolumeToResolution(100, -12800, 0, 256) == 0);
    assert(quantizeVolumeToResolution(-20000, -12800, 0, 256) == -12800);
}

} // namespace

int main() {
    rejectsAnIncompleteStereoUnit();
    failedDefaultsCannotConfirmUnityOrLeakSamples();
    checksEveryControlAndReplaysTheWholeRequestAfterFailure();
    zeroGainStillSilencesADeviceWithoutMuteControls();
    restoresUnmutedOriginalAfterVolumeMute();
    restoresMutedOriginal();
    restoresUnknownOriginalAsUnmuted();
    quantizesHardwareVolumeToDeviceSteps();
    keepsRequestedVolumeWithoutUsableResolution();
    return 0;
}
